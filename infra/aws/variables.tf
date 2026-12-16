variable "region" {
  type    = string
  default = "us-east-1"
}

variable "domain" {
  description = "Host name of the app. Point its DNS record at the public_ip output; Caddy then gets the certificate."
  type        = string
}

variable "from_address" {
  description = "Sender of the alert emails"
  type        = string
}

variable "operator_email" {
  description = "Receives the CloudWatch alarms"
  type        = string
}

variable "image" {
  description = "Container image of the service"
  type        = string
  default     = "ghcr.io/pritichaudhariii/crossline-service:latest"
}

variable "instance_type" {
  type    = string
  default = "t4g.small"
}

variable "alpaca_key_id" {
  type      = string
  sensitive = true
}

variable "alpaca_secret_key" {
  type      = string
  sensitive = true
}

variable "notifier_jar" {
  type    = string
  default = "../../notifier/target/notifier.jar"
}
