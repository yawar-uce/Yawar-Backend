# Edge API (ADR-051, YAW-252): an Amazon API Gateway HTTP API in front of the API Gateway (Spring Cloud Gateway), not
# instead of it. It rejects forged or expired tokens before the cluster (JWT authorizer), throttles the whole stage, keeps
# an AWS-side access log, and forwards everything else through a VPC Link to the NLB listener 443 and ingress-nginx.
# The API Gateway still does the realm-role RBAC, the per-user limit, the circuit breakers and CORS.
# Off by default (edge_api_enabled in the env roots): nothing here exists unless an environment turns it on.

locals {
  # Explicit order and names, so the format is reviewed in one place. Never the Authorization header, token claims,
  # request or response bodies or the query string (LOPDP).
  access_log_format = jsonencode({
    requestId               = "$context.requestId"
    requestTime             = "$context.requestTime"
    sourceIp                = "$context.identity.sourceIp"
    httpMethod              = "$context.httpMethod"
    routeKey                = "$context.routeKey"
    path                    = "$context.path"
    status                  = "$context.status"
    protocol                = "$context.protocol"
    responseLength          = "$context.responseLength"
    integrationStatus       = "$context.integrationStatus"
    integrationLatencyMs    = "$context.integrationLatency"
    responseLatencyMs       = "$context.responseLatency"
    authorizerError         = "$context.authorizer.error"
    integrationErrorMessage = "$context.integrationErrorMessage"
  })
}

# ---- VPC Link: network interfaces in the private subnets; it may only reach the load balancer on 443 ----
resource "aws_security_group" "vpc_link" {
  name        = "${var.name}-edge-vpc-link"
  description = "Yawar Edge API VPC Link"
  vpc_id      = var.vpc_id
  tags        = { Name = "${var.name}-edge-vpc-link" }
}

resource "aws_vpc_security_group_egress_rule" "to_nlb" {
  security_group_id            = aws_security_group.vpc_link.id
  referenced_security_group_id = var.nlb_security_group_id
  ip_protocol                  = "tcp"
  from_port                    = 443
  to_port                      = 443
  description                  = "TLS to the network load balancer"
}

# Needs the service-linked role AWSServiceRoleForAPIGateway (ADR-051, verify in the lab before any apply).
resource "aws_apigatewayv2_vpc_link" "this" {
  name               = "${var.name}-edge"
  subnet_ids         = var.subnet_ids
  security_group_ids = [aws_security_group.vpc_link.id]
  tags               = { Name = "${var.name}-edge" }
}

# ---- The API ----
resource "aws_apigatewayv2_api" "this" {
  name          = "${var.name}-edge"
  protocol_type = "HTTP"
  description   = "Yawar Edge API in front of the API Gateway (ADR-051)"
  # No cors_configuration: the API Gateway owns CORS (one list of origins per environment, ADR-045).

  lifecycle {
    precondition {
      condition     = var.nlb_listener_arn != "" && var.nlb_security_group_id != ""
      error_message = "The Edge API needs the network load balancer of the environment (load_balancer = true): QA has none."
    }
  }

  tags = { Name = "${var.name}-edge" }
}

resource "aws_apigatewayv2_authorizer" "jwt" {
  api_id           = aws_apigatewayv2_api.this.id
  name             = "keycloak"
  authorizer_type  = "JWT"
  identity_sources = ["$request.header.Authorization"]

  jwt_configuration {
    issuer   = var.jwt_issuer
    audience = var.jwt_audience
  }
}

resource "aws_apigatewayv2_integration" "nlb" {
  api_id                 = aws_apigatewayv2_api.this.id
  integration_type       = "HTTP_PROXY"
  integration_method     = "ANY"
  integration_uri        = var.nlb_listener_arn
  connection_type        = "VPC_LINK"
  connection_id          = aws_apigatewayv2_vpc_link.this.id
  payload_format_version = "1.0"
  timeout_milliseconds   = var.integration_timeout_ms
  request_parameters     = var.integration_request_parameters

  tls_config {
    server_name_to_verify = var.upstream_host
  }
}

# Every path of the API needs a signed-in user (the API Gateway denies what it does not list), so the default route has
# the authorizer and no route is public. /health/* and /info are Kubernetes probes and are not published here.
resource "aws_apigatewayv2_route" "default" {
  api_id             = aws_apigatewayv2_api.this.id
  route_key          = "$default"
  target             = "integrations/${aws_apigatewayv2_integration.nlb.id}"
  authorization_type = "JWT"
  authorizer_id      = aws_apigatewayv2_authorizer.jwt.id
}

# A browser's CORS preflight carries no Authorization header: with the authorizer it would get 401. It goes through to
# the API Gateway, which answers it (CORS stays there).
resource "aws_apigatewayv2_route" "preflight" {
  api_id             = aws_apigatewayv2_api.this.id
  route_key          = "OPTIONS /{proxy+}"
  target             = "integrations/${aws_apigatewayv2_integration.nlb.id}"
  authorization_type = "NONE"
}

# ---- Access logs ----
# The log holds the source IP of every request, which is personal data under the LOPDP: security and abuse analysis only,
# kept for access_log_retention_days (7 by default) and not copied elsewhere. A longer retention needs a stated purpose.
resource "aws_cloudwatch_log_group" "access" {
  name              = "/aws/apigateway/${var.name}-edge"
  retention_in_days = var.access_log_retention_days
  tags              = { Name = "${var.name}-edge-access" }
}

resource "aws_apigatewayv2_stage" "default" {
  api_id      = aws_apigatewayv2_api.this.id
  name        = "$default" # the paths reach the API Gateway unchanged (/api/v1/...)
  auto_deploy = true

  # One budget for every client: an HTTP API has no per-client throttling key, so one heavy client can use all of it (the
  # per-user limit is in the API Gateway). Not a per-user rule.
  default_route_settings {
    throttling_rate_limit    = var.throttling_rate_limit
    throttling_burst_limit   = var.throttling_burst_limit
    detailed_metrics_enabled = false
  }

  # The preflight route has no authorizer, so anyone can send it: its own, lower limits keep unauthenticated traffic from
  # spending the budget meant for signed-in users.
  route_settings {
    route_key                = aws_apigatewayv2_route.preflight.route_key
    throttling_rate_limit    = var.preflight_throttling_rate_limit
    throttling_burst_limit   = var.preflight_throttling_burst_limit
    detailed_metrics_enabled = false
  }

  access_log_settings {
    destination_arn = aws_cloudwatch_log_group.access.arn
    format          = local.access_log_format
  }

  tags = { Name = "${var.name}-edge" }
}
