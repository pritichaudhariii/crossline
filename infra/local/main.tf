# The messaging module applied to LocalStack. docker compose runs this before the app starts.

variable "endpoint" {
  type    = string
  default = "http://localhost:4566"
}

variable "notifier_jar" {
  type    = string
  default = "../../notifier/target/notifier.jar"
}

provider "aws" {
  region                      = "us-east-1"
  access_key                  = "test"
  secret_key                  = "test"
  skip_credentials_validation = true
  skip_metadata_api_check     = true
  skip_requesting_account_id  = true

  endpoints {
    cloudwatch     = var.endpoint
    cloudwatchlogs = var.endpoint
    dynamodb       = var.endpoint
    iam            = var.endpoint
    lambda         = var.endpoint
    ses            = var.endpoint
    sns            = var.endpoint
    sqs            = var.endpoint
    sts            = var.endpoint
  }
}

module "messaging" {
  source       = "../messaging"
  notifier_jar = var.notifier_jar
  from_address = "alerts@crossline.example"
}

output "topic_arn" {
  value = module.messaging.topic_arn
}
