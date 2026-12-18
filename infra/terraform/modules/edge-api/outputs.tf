output "api_id" {
  value = aws_apigatewayv2_api.this.id
}

output "invoke_url" {
  description = "https://<id>.execute-api.<region>.amazonaws.com: the host clients use (no custom domain: ACM is not available in AWS Academy)."
  value       = aws_apigatewayv2_api.this.api_endpoint
}

output "vpc_link_id" {
  value = aws_apigatewayv2_vpc_link.this.id
}

output "vpc_link_security_group_id" {
  value = aws_security_group.vpc_link.id
}

output "access_log_group" {
  value = aws_cloudwatch_log_group.access.name
}

# What the environment passed, so that the root tests can assert the wiring (the issuer of the realm, the upstream host).
output "jwt_issuer" {
  value = aws_apigatewayv2_authorizer.jwt.jwt_configuration[0].issuer
}

output "upstream_host" {
  value = aws_apigatewayv2_integration.nlb.tls_config[0].server_name_to_verify
}

output "integration_request_parameters" {
  value = aws_apigatewayv2_integration.nlb.request_parameters
}
