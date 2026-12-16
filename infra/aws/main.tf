# Crossline on AWS: the messaging module, and one EC2 instance running the service, PostgreSQL and
# Caddy under Docker Compose. The database lives on its own volume and outlives the instance.

terraform {
  required_version = ">= 1.9"
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
    random = {
      source  = "hashicorp/random"
      version = "~> 3.7"
    }
  }
}

provider "aws" {
  region = var.region
  default_tags {
    tags = { app = "crossline" }
  }
}

resource "aws_sns_topic" "operators" {
  name = "crossline-operators"
}

resource "aws_sns_topic_subscription" "operators" {
  topic_arn = aws_sns_topic.operators.arn
  protocol  = "email"
  endpoint  = var.operator_email
}

module "messaging" {
  source          = "../messaging"
  notifier_jar    = var.notifier_jar
  from_address    = var.from_address
  alarm_topic_arn = aws_sns_topic.operators.arn
}

# --- Secrets, read by the instance when it boots ------------------------------------------------

resource "random_password" "generated" {
  for_each = toset(["jwt-secret", "db-password"])
  length   = 48
  special  = false
}

locals {
  secrets = {
    jwt-secret        = random_password.generated["jwt-secret"].result
    db-password       = random_password.generated["db-password"].result
    alpaca-key-id     = var.alpaca_key_id
    alpaca-secret-key = var.alpaca_secret_key
  }
}

resource "aws_ssm_parameter" "secret" {
  for_each = toset(["jwt-secret", "db-password", "alpaca-key-id", "alpaca-secret-key"])
  name     = "/crossline/${each.key}"
  type     = "SecureString"
  value    = local.secrets[each.key]
}

# --- The instance -------------------------------------------------------------------------------

data "aws_vpc" "default" {
  default = true
}

data "aws_subnets" "default" {
  filter {
    name   = "vpc-id"
    values = [data.aws_vpc.default.id]
  }
  filter {
    name   = "default-for-az"
    values = ["true"]
  }
}

data "aws_subnet" "chosen" {
  id = sort(data.aws_subnets.default.ids)[0]
}

data "aws_ssm_parameter" "al2023" {
  name = "/aws/service/ami-amazon-linux-latest/al2023-ami-kernel-default-arm64"
}

resource "aws_security_group" "app" {
  name        = "crossline"
  description = "Web traffic in, everything out. No SSH: use Session Manager."
  vpc_id      = data.aws_vpc.default.id
}

resource "aws_vpc_security_group_ingress_rule" "web" {
  for_each          = toset(["80", "443"])
  security_group_id = aws_security_group.app.id
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "tcp"
  from_port         = tonumber(each.key)
  to_port           = tonumber(each.key)
}

resource "aws_vpc_security_group_egress_rule" "all" {
  security_group_id = aws_security_group.app.id
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "-1"
}

data "aws_iam_policy_document" "assume_ec2" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["ec2.amazonaws.com"]
    }
  }
}

resource "aws_iam_role" "app" {
  name               = "crossline-app"
  assume_role_policy = data.aws_iam_policy_document.assume_ec2.json
}

data "aws_iam_policy_document" "app" {
  statement {
    actions   = ["sns:Publish"]
    resources = [module.messaging.topic_arn]
  }
  # The topic is encrypted with the key AWS manages for SNS, and the publisher needs to use it.
  statement {
    actions   = ["kms:GenerateDataKey", "kms:Decrypt"]
    resources = ["*"]
    condition {
      test     = "StringEquals"
      variable = "kms:ViaService"
      values   = ["sns.${var.region}.amazonaws.com"]
    }
  }
  statement {
    actions   = ["sqs:GetQueueUrl", "sqs:ReceiveMessage", "sqs:DeleteMessage"]
    resources = module.messaging.service_queue_arns
  }
  statement {
    actions   = ["ssm:GetParameters"]
    resources = [for p in aws_ssm_parameter.secret : p.arn]
  }
  statement {
    actions   = ["logs:CreateLogStream", "logs:PutLogEvents"]
    resources = ["${aws_cloudwatch_log_group.app.arn}:*"]
  }
}

resource "aws_iam_role_policy" "app" {
  name   = "app"
  role   = aws_iam_role.app.id
  policy = data.aws_iam_policy_document.app.json
}

resource "aws_iam_role_policy_attachment" "session_manager" {
  role       = aws_iam_role.app.name
  policy_arn = "arn:aws:iam::aws:policy/AmazonSSMManagedInstanceCore"
}

resource "aws_iam_instance_profile" "app" {
  name = "crossline-app"
  role = aws_iam_role.app.name
}

resource "aws_cloudwatch_log_group" "app" {
  name              = "/crossline/app"
  retention_in_days = 30
}

resource "aws_instance" "app" {
  ami                         = data.aws_ssm_parameter.al2023.insecure_value
  instance_type               = var.instance_type
  subnet_id                   = data.aws_subnet.chosen.id
  vpc_security_group_ids      = [aws_security_group.app.id]
  iam_instance_profile        = aws_iam_instance_profile.app.name
  user_data_replace_on_change = true
  user_data = templatefile("${path.module}/boot.sh.tftpl", {
    region    = var.region
    domain    = var.domain
    image     = var.image
    topic_arn = module.messaging.topic_arn
    log_group = aws_cloudwatch_log_group.app.name
    volume_id = aws_ebs_volume.database.id
  })

  metadata_options {
    http_tokens                 = "required"
    http_put_response_hop_limit = 2 # the service's container is one hop further away
  }

  root_block_device {
    volume_type = "gp3"
    volume_size = 16
    encrypted   = true
  }

  lifecycle {
    ignore_changes = [ami] # a new Amazon Linux release should not replace the instance by itself
  }

  tags = { Name = "crossline" }
}

resource "aws_ebs_volume" "database" {
  availability_zone = data.aws_subnet.chosen.availability_zone
  type              = "gp3"
  size              = 20
  encrypted         = true
  tags              = { Name = "crossline-database" }

  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_volume_attachment" "database" {
  device_name                    = "/dev/sdf"
  volume_id                      = aws_ebs_volume.database.id
  instance_id                    = aws_instance.app.id
  stop_instance_before_detaching = true
}

resource "aws_eip" "app" {
  instance = aws_instance.app.id
}

resource "aws_cloudwatch_metric_alarm" "instance" {
  alarm_name          = "crossline-instance"
  alarm_description   = "The EC2 instance is failing its status checks."
  namespace           = "AWS/EC2"
  metric_name         = "StatusCheckFailed"
  dimensions          = { InstanceId = aws_instance.app.id }
  statistic           = "Maximum"
  period              = 60
  evaluation_periods  = 3
  threshold           = 0
  comparison_operator = "GreaterThanThreshold"
  alarm_actions       = [aws_sns_topic.operators.arn]
}

output "public_ip" {
  value = aws_eip.app.public_ip
}
