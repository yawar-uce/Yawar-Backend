# Runs without AWS: terraform test (mocked provider).
mock_provider "aws" {
  mock_resource "aws_cloudwatch_log_group" {
    defaults = { arn = "arn:aws:logs:us-east-1:123456789012:log-group:/aws/apigateway/yawar-production-edge" }
  }
}

variables {
  name                  = "yawar-production"
  vpc_id                = "vpc-0123456789abcdef0"
  subnet_ids            = ["subnet-0aaaaaaaaaaaaaaaa", "subnet-0bbbbbbbbbbbbbbbb"]
  nlb_listener_arn      = "arn:aws:elasticloadbalancing:us-east-1:123456789012:listener/net/yawar-production-nlb/0123456789abcdef/0123456789abcdef"
  nlb_security_group_id = "sg-0cccccccccccccccc"
  upstream_host         = "yawar.example.org"
  jwt_issuer            = "https://yawar.example.org/auth/realms/yawar-production"
}

run "jwt_authorizer_uses_issuer_and_audience_of_the_variables" {
  command = apply

  assert {
    condition     = aws_apigatewayv2_authorizer.jwt.authorizer_type == "JWT" && aws_apigatewayv2_authorizer.jwt.jwt_configuration[0].issuer == "https://yawar.example.org/auth/realms/yawar-production"
    error_message = "the authorizer validates the issuer of the Keycloak realm"
  }
  assert {
    condition     = aws_apigatewayv2_authorizer.jwt.jwt_configuration[0].audience == toset(["yawar-api"]) && aws_apigatewayv2_authorizer.jwt.identity_sources == toset(["$request.header.Authorization"])
    error_message = "audience yawar-api, token from the Authorization header"
  }
}

run "audience_and_issuer_follow_the_variables" {
  command = apply
  variables {
    jwt_issuer   = "https://yawar-qa-1-2-3-4.sslip.io/auth/realms/yawar-qa"
    jwt_audience = ["yawar-api", "other"]
  }

  assert {
    condition     = aws_apigatewayv2_authorizer.jwt.jwt_configuration[0].issuer == "https://yawar-qa-1-2-3-4.sslip.io/auth/realms/yawar-qa" && length(aws_apigatewayv2_authorizer.jwt.jwt_configuration[0].audience) == 2
    error_message = "issuer and audience come from the variables"
  }
}

run "default_route_is_authorized_and_only_preflight_is_open" {
  command = apply

  assert {
    condition     = aws_apigatewayv2_route.default.route_key == "$default" && aws_apigatewayv2_route.default.authorization_type == "JWT" && aws_apigatewayv2_route.default.authorizer_id == aws_apigatewayv2_authorizer.jwt.id
    error_message = "the default route needs a valid token"
  }
  assert {
    condition     = aws_apigatewayv2_route.preflight.route_key == "OPTIONS /{proxy+}" && aws_apigatewayv2_route.preflight.authorization_type == "NONE"
    error_message = "the CORS preflight carries no token and goes to the API Gateway"
  }
  assert {
    condition     = aws_apigatewayv2_api.this.protocol_type == "HTTP" && length(aws_apigatewayv2_api.this.cors_configuration) == 0
    error_message = "an HTTP API with no CORS of its own: the API Gateway owns CORS"
  }
}

run "integration_goes_through_the_vpc_link_to_the_nlb" {
  command = apply

  assert {
    condition     = aws_apigatewayv2_integration.nlb.connection_type == "VPC_LINK" && aws_apigatewayv2_integration.nlb.integration_type == "HTTP_PROXY" && aws_apigatewayv2_integration.nlb.integration_uri == var.nlb_listener_arn
    error_message = "private integration to the NLB listener"
  }
  assert {
    condition     = aws_apigatewayv2_integration.nlb.tls_config[0].server_name_to_verify == "yawar.example.org"
    error_message = "the certificate of the listener is checked against the public host"
  }
}

run "vpc_link_is_in_the_private_subnets_and_reaches_only_the_nlb" {
  command = apply

  assert {
    condition     = aws_apigatewayv2_vpc_link.this.subnet_ids == toset(var.subnet_ids) && contains(aws_apigatewayv2_vpc_link.this.security_group_ids, aws_security_group.vpc_link.id)
    error_message = "the VPC Link uses the subnets of the variable and its own security group"
  }
  assert {
    condition     = aws_vpc_security_group_egress_rule.to_nlb.referenced_security_group_id == "sg-0cccccccccccccccc" && aws_vpc_security_group_egress_rule.to_nlb.from_port == 443 && aws_vpc_security_group_egress_rule.to_nlb.to_port == 443 && aws_vpc_security_group_egress_rule.to_nlb.cidr_ipv4 == null
    error_message = "egress only to the security group of the NLB on 443"
  }
  assert {
    condition     = length(aws_security_group.vpc_link.egress) == 0 && length(aws_security_group.vpc_link.ingress) == 0
    error_message = "no inline rules: the only rule of the VPC Link security group is the egress rule to the NLB above, and it accepts no ingress"
  }
}

run "throttling_is_set_on_the_stage" {
  command = apply

  assert {
    condition     = aws_apigatewayv2_stage.default.default_route_settings[0].throttling_rate_limit == 50 && aws_apigatewayv2_stage.default.default_route_settings[0].throttling_burst_limit == 100
    error_message = "default flood guard: 50 requests per second, burst 100"
  }
}

run "the_preflight_route_has_its_own_lower_limits" {
  command = apply

  assert {
    condition     = length([for r in aws_apigatewayv2_stage.default.route_settings : r if r.route_key == "OPTIONS /{proxy+}" && r.throttling_rate_limit == 10 && r.throttling_burst_limit == 20]) == 1
    error_message = "unauthenticated preflights have their own route settings: 10 requests per second, burst 20"
  }
  assert {
    condition     = length(aws_apigatewayv2_stage.default.route_settings) == 1 && aws_apigatewayv2_route.preflight.route_key == "OPTIONS /{proxy+}"
    error_message = "only the preflight route has route settings and its key is the route of the module"
  }
}

run "preflight_limits_follow_the_variables" {
  command = apply
  variables {
    preflight_throttling_rate_limit  = 2
    preflight_throttling_burst_limit = 4
  }

  assert {
    condition     = length([for r in aws_apigatewayv2_stage.default.route_settings : r if r.route_key == "OPTIONS /{proxy+}" && r.throttling_rate_limit == 2 && r.throttling_burst_limit == 4]) == 1
    error_message = "the preflight limits come from their variables"
  }
}

run "throttling_follows_the_variables" {
  command = apply
  variables {
    throttling_rate_limit  = 10
    throttling_burst_limit = 20
  }

  assert {
    condition     = aws_apigatewayv2_stage.default.default_route_settings[0].throttling_rate_limit == 10 && aws_apigatewayv2_stage.default.default_route_settings[0].throttling_burst_limit == 20
    error_message = "rate and burst come from the variables"
  }
}

run "access_log_group_and_a_format_without_secrets" {
  command = apply

  assert {
    condition     = aws_cloudwatch_log_group.access.retention_in_days == 7 && aws_cloudwatch_log_group.access.name == "/aws/apigateway/yawar-production-edge"
    error_message = "a log group with retention"
  }
  assert {
    condition     = aws_apigatewayv2_stage.default.access_log_settings[0].destination_arn == aws_cloudwatch_log_group.access.arn && can(jsondecode(aws_apigatewayv2_stage.default.access_log_settings[0].format))
    error_message = "the stage writes JSON to that log group"
  }
  assert {
    condition     = !strcontains(lower(aws_apigatewayv2_stage.default.access_log_settings[0].format), "authorization") && !strcontains(lower(aws_apigatewayv2_stage.default.access_log_settings[0].format), "claims") && !strcontains(lower(aws_apigatewayv2_stage.default.access_log_settings[0].format), "token") && !strcontains(lower(aws_apigatewayv2_stage.default.access_log_settings[0].format), "body") && !strcontains(lower(aws_apigatewayv2_stage.default.access_log_settings[0].format), "query")
    error_message = "the access log never has the Authorization header, token claims, bodies or the query string (LOPDP)"
  }
  assert {
    condition     = strcontains(aws_apigatewayv2_stage.default.access_log_settings[0].format, "$context.requestId") && strcontains(aws_apigatewayv2_stage.default.access_log_settings[0].format, "$context.authorizer.error")
    error_message = "the log has the request id and the authorizer error to debug a 401"
  }
}

run "retention_follows_the_variable" {
  command = apply
  variables {
    access_log_retention_days = 30
  }

  assert {
    condition     = aws_cloudwatch_log_group.access.retention_in_days == 30
    error_message = "retention comes from the variable"
  }
}

run "the_host_mapping_reaches_the_integration" {
  command = apply
  variables {
    integration_request_parameters = { "overwrite:header.host" = "yawar.example.org" }
  }

  assert {
    condition     = aws_apigatewayv2_integration.nlb.request_parameters["overwrite:header.host"] == "yawar.example.org" && output.integration_request_parameters["overwrite:header.host"] == "yawar.example.org"
    error_message = "the Host mapping of the variable is on the integration"
  }
}

run "no_host_mapping_by_default_in_the_module" {
  command = apply

  assert {
    condition     = length(output.integration_request_parameters) == 0 && output.upstream_host == "yawar.example.org" && output.jwt_issuer == "https://yawar.example.org/auth/realms/yawar-production"
    error_message = "the module itself maps nothing (the env roots do) and publishes the host and the issuer it was given"
  }
}

run "stage_rate_must_be_above_zero" {
  command = plan
  variables {
    throttling_rate_limit = 0
  }
  expect_failures = [var.throttling_rate_limit]
}

run "stage_burst_must_be_at_least_one" {
  command = plan
  variables {
    throttling_burst_limit = 0
  }
  expect_failures = [var.throttling_burst_limit]
}

run "preflight_rate_cannot_exceed_the_stage_or_be_zero" {
  command = plan
  variables {
    preflight_throttling_rate_limit = 51
  }
  expect_failures = [var.preflight_throttling_rate_limit]
}

run "preflight_rate_zero_is_refused" {
  command = plan
  variables {
    preflight_throttling_rate_limit = 0
  }
  expect_failures = [var.preflight_throttling_rate_limit]
}

run "preflight_burst_cannot_exceed_the_stage" {
  command = plan
  variables {
    preflight_throttling_burst_limit = 101
  }
  expect_failures = [var.preflight_throttling_burst_limit]
}

run "no_load_balancer_no_edge_api" {
  command = plan
  variables {
    nlb_listener_arn      = ""
    nlb_security_group_id = ""
  }
  expect_failures = [aws_apigatewayv2_api.this]
}

run "issuer_must_be_https" {
  command = plan
  variables {
    jwt_issuer = "http://yawar.example.org/auth/realms/yawar-production"
  }
  expect_failures = [var.jwt_issuer]
}

run "audience_cannot_be_empty" {
  command = plan
  variables {
    jwt_audience = []
  }
  expect_failures = [var.jwt_audience]
}
