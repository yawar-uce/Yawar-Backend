# Edge API: Amazon API Gateway HTTP API in front of the API Gateway (ADR-051, YAW-252). Off by default: with
# edge_api_enabled = false nothing here exists and the traffic path is the one of today. Production has the network load balancer.
# AWS Academy limits to check by hand before turning it on are listed in ADR-051.
variable "edge_api_enabled" {
  type        = bool
  default     = false
  description = "Create the VPC Link, the HTTP API with its JWT authorizer, the stage and the access log group."
}

variable "edge_keycloak_realm" {
  type        = string
  default     = "yawar-production"
  description = "Keycloak realm whose tokens the Edge API accepts (issuer <public url>/auth/realms/<realm>)."
}

variable "edge_jwt_audience" {
  type        = list(string)
  default     = ["yawar-api"]
  description = "Accepted audience of the access tokens."
}

variable "edge_throttling_rate_limit" {
  type        = number
  default     = 50
  description = "Requests per second of the whole API: a flood guard shared by all clients (the per-user limit is in the API Gateway)."
}

variable "edge_throttling_burst_limit" {
  type        = number
  default     = 100
  description = "Burst of the whole API (shared by all clients)."
}

variable "edge_preflight_throttling_rate_limit" {
  type        = number
  default     = 10
  description = "Requests per second of the unauthenticated CORS preflight route (lower than the stage)."
}

variable "edge_preflight_throttling_burst_limit" {
  type        = number
  default     = 20
  description = "Burst of the unauthenticated CORS preflight route."
}

variable "edge_override_host_header" {
  type        = bool
  default     = true
  description = "Send the public host as the Host header to the load balancer (parameter mapping overwrite:header.host), so that ingress-nginx matches its rule. Set false if the Edge API refuses to override Host (ADR-051, lab item 5); then add a host-less Ingress rule for /api."
}

variable "edge_access_log_retention_days" {
  type        = number
  default     = 7
  description = "Days the access logs (source IPs: personal data, LOPDP) are kept in CloudWatch Logs."
}

locals {
  edge_upstream_host = trimprefix(module.cluster.public_url, "https://")
}

module "edge_api" {
  count  = var.edge_api_enabled ? 1 : 0
  source = "../../modules/edge-api"

  name                  = "yawar-production"
  vpc_id                = module.cluster.vpc_id
  subnet_ids            = module.cluster.private_subnet_ids
  nlb_listener_arn      = lookup(module.cluster.nlb_listener_arns, "443", "")
  nlb_security_group_id = module.cluster.nlb_security_group_id != null ? module.cluster.nlb_security_group_id : ""
  upstream_host         = local.edge_upstream_host

  jwt_issuer                       = "${module.cluster.public_url}/auth/realms/${var.edge_keycloak_realm}"
  jwt_audience                     = var.edge_jwt_audience
  throttling_rate_limit            = var.edge_throttling_rate_limit
  throttling_burst_limit           = var.edge_throttling_burst_limit
  preflight_throttling_rate_limit  = var.edge_preflight_throttling_rate_limit
  preflight_throttling_burst_limit = var.edge_preflight_throttling_burst_limit
  access_log_retention_days        = var.edge_access_log_retention_days
  integration_request_parameters   = var.edge_override_host_header ? { "overwrite:header.host" = local.edge_upstream_host } : {}
}
