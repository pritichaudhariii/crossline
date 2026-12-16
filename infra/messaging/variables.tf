variable "name" {
  description = "Prefix for every resource"
  type        = string
  default     = "crossline"
}

variable "notifier_jar" {
  description = "Path to notifier/target/notifier.jar"
  type        = string
}

variable "from_address" {
  description = "Sender of the alert emails. AWS mails this address a link to confirm it."
  type        = string
}

variable "alarm_topic_arn" {
  description = "SNS topic that receives the CloudWatch alarms, or null for none"
  type        = string
  default     = null
}
