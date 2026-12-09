# Optional: stops the production instances every night; the next deployment (terraform apply) starts them again.
# Off by default, because production has to stay up.
variable "nightly_stop" {
  type        = bool
  default     = false
  description = "Create the Lambda and the EventBridge rule that stop the instances every night."
}

variable "stop_schedule" {
  type    = string
  default = "cron(0 5 * * ? *)" # 05:00 UTC = 00:00 in Ecuador
}

data "aws_iam_role" "lab" {
  count = var.nightly_stop ? 1 : 0
  name  = "LabRole"
}

data "archive_file" "nightly_stop" {
  count       = var.nightly_stop ? 1 : 0
  type        = "zip"
  source_file = "${path.module}/lambda/stop_instances.py"
  output_path = "${path.module}/.build/stop_instances.zip"
}

resource "aws_lambda_function" "nightly_stop" {
  count            = var.nightly_stop ? 1 : 0
  function_name    = "yawar-production-nightly-stop"
  role             = data.aws_iam_role.lab[0].arn
  runtime          = "python3.13"
  handler          = "stop_instances.handler"
  filename         = data.archive_file.nightly_stop[0].output_path
  source_code_hash = data.archive_file.nightly_stop[0].output_base64sha256
  timeout          = 60
  environment {
    variables = { PROJECT = "yawar", ENVIRONMENT = "production" }
  }
}

resource "aws_cloudwatch_event_rule" "nightly_stop" {
  count               = var.nightly_stop ? 1 : 0
  name                = "yawar-production-nightly-stop"
  schedule_expression = var.stop_schedule
}

resource "aws_cloudwatch_event_target" "nightly_stop" {
  count = var.nightly_stop ? 1 : 0
  rule  = aws_cloudwatch_event_rule.nightly_stop[0].name
  arn   = aws_lambda_function.nightly_stop[0].arn
}

resource "aws_lambda_permission" "nightly_stop" {
  count         = var.nightly_stop ? 1 : 0
  statement_id  = "AllowEventBridge"
  action        = "lambda:InvokeFunction"
  function_name = aws_lambda_function.nightly_stop[0].function_name
  principal     = "events.amazonaws.com"
  source_arn    = aws_cloudwatch_event_rule.nightly_stop[0].arn
}

# A state that already has them: with nightly_stop off, apply deletes them.
moved {
  from = aws_lambda_function.nightly_stop
  to   = aws_lambda_function.nightly_stop[0]
}

moved {
  from = aws_cloudwatch_event_rule.nightly_stop
  to   = aws_cloudwatch_event_rule.nightly_stop[0]
}

moved {
  from = aws_cloudwatch_event_target.nightly_stop
  to   = aws_cloudwatch_event_target.nightly_stop[0]
}

moved {
  from = aws_lambda_permission.nightly_stop
  to   = aws_lambda_permission.nightly_stop[0]
}
