# Stops the production instances every night; the next deployment (terraform apply) starts them again.
variable "stop_schedule" {
  type    = string
  default = "cron(0 5 * * ? *)" # 05:00 UTC = 00:00 in Ecuador
}

data "aws_iam_role" "lab" {
  name = "LabRole"
}

data "archive_file" "nightly_stop" {
  type        = "zip"
  source_file = "${path.module}/lambda/stop_instances.py"
  output_path = "${path.module}/.build/stop_instances.zip"
}

resource "aws_lambda_function" "nightly_stop" {
  function_name    = "yawar-production-nightly-stop"
  role             = data.aws_iam_role.lab.arn
  runtime          = "python3.13"
  handler          = "stop_instances.handler"
  filename         = data.archive_file.nightly_stop.output_path
  source_code_hash = data.archive_file.nightly_stop.output_base64sha256
  timeout          = 60
  environment {
    variables = { PROJECT = "yawar", ENVIRONMENT = "production" }
  }
}

resource "aws_cloudwatch_event_rule" "nightly_stop" {
  name                = "yawar-production-nightly-stop"
  schedule_expression = var.stop_schedule
}

resource "aws_cloudwatch_event_target" "nightly_stop" {
  rule = aws_cloudwatch_event_rule.nightly_stop.name
  arn  = aws_lambda_function.nightly_stop.arn
}

resource "aws_lambda_permission" "nightly_stop" {
  statement_id  = "AllowEventBridge"
  action        = "lambda:InvokeFunction"
  function_name = aws_lambda_function.nightly_stop.function_name
  principal     = "events.amazonaws.com"
  source_arn    = aws_cloudwatch_event_rule.nightly_stop.arn
}
