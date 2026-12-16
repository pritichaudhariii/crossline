output "topic_arn" {
  value = aws_sns_topic.alerts.arn
}

output "service_queue_arns" {
  description = "The queues the service reads"
  value       = [for q in ["push", "history"] : aws_sqs_queue.main[q].arn]
}
