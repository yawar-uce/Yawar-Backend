variable "name" {
  type        = string
  description = "Prefix of every resource, e.g. yawar-production."
}

variable "vpc_id" {
  type        = string
  description = "VPC of the Kubernetes cluster (output vpc_id of the yawar-k8s module)."
}

variable "subnet_ids" {
  type        = list(string)
  description = "Private subnets for the VPC Link network interfaces (one per zone)."
  validation {
    condition     = length(var.subnet_ids) >= 1
    error_message = "The VPC Link needs at least one subnet."
  }
}

variable "nlb_listener_arn" {
  type        = string
  description = "ARN of the TLS-passing listener 443 of the network load balancer. Empty when the environment has no load balancer."
}

variable "nlb_security_group_id" {
  type        = string
  description = "Security group of the network load balancer: the only destination the VPC Link may reach."
  default     = ""
}

variable "upstream_host" {
  type        = string
  description = "Public host name of the environment, the name in the certificate of the NLB listener (server_name_to_verify)."
  validation {
    condition     = !can(regex("[/:]", var.upstream_host)) && var.upstream_host != ""
    error_message = "upstream_host is a host name only, without scheme, port or path."
  }
}

variable "jwt_issuer" {
  type        = string
  description = "Issuer of the tokens: https://<host>/auth/realms/<realm>. The same value the services use as KEYCLOAK_ISSUER_URI."
  validation {
    condition     = startswith(var.jwt_issuer, "https://") && !endswith(var.jwt_issuer, "/")
    error_message = "jwt_issuer is an https URL without a trailing slash."
  }
}

variable "jwt_audience" {
  type        = list(string)
  default     = ["yawar-api"]
  description = "Accepted audiences of the access token (the API Gateway checks yawar-api too)."
  validation {
    condition     = length(var.jwt_audience) >= 1
    error_message = "At least one audience is required: a token without the right audience must be rejected."
  }
}

variable "throttling_rate_limit" {
  type        = number
  default     = 50
  description = "Requests per second of the stage: a flood guard, not a per-user limit (that stays in the API Gateway). One budget shared by all clients: an HTTP API has no per-client key."
  validation {
    condition     = var.throttling_rate_limit > 0
    error_message = "throttling_rate_limit must be above 0 (0 would reject every request)."
  }
}

variable "throttling_burst_limit" {
  type        = number
  default     = 100
  description = "Burst of the stage (shared by all clients)."
  validation {
    condition     = var.throttling_burst_limit >= 1
    error_message = "throttling_burst_limit must be at least 1."
  }
}

variable "preflight_throttling_rate_limit" {
  type        = number
  default     = 10
  description = "Requests per second of the route OPTIONS /{proxy+}, which has no authorizer: lower than the stage so that anonymous preflights cannot spend the budget of signed-in users."
  validation {
    condition     = var.preflight_throttling_rate_limit > 0 && var.preflight_throttling_rate_limit <= var.throttling_rate_limit
    error_message = "preflight_throttling_rate_limit is above 0 and not above throttling_rate_limit."
  }
}

variable "preflight_throttling_burst_limit" {
  type        = number
  default     = 20
  description = "Burst of the route OPTIONS /{proxy+}."
  validation {
    condition     = var.preflight_throttling_burst_limit >= 1 && var.preflight_throttling_burst_limit <= var.throttling_burst_limit
    error_message = "preflight_throttling_burst_limit is at least 1 and not above throttling_burst_limit."
  }
}

variable "integration_timeout_ms" {
  type        = number
  default     = 29000
  description = "Timeout towards the cluster (50 to 30000). Long operations are 202 + WebSocket, so 30 s is enough."
  validation {
    condition     = var.integration_timeout_ms >= 50 && var.integration_timeout_ms <= 30000
    error_message = "An HTTP API integration timeout is between 50 and 30000 ms."
  }
}

variable "integration_request_parameters" {
  type        = map(string)
  default     = {}
  description = "Parameter mapping of the integration. The environment roots pass { \"overwrite:header.host\" = <public host> } so that ingress-nginx sees the host of its rule; set {} if the Edge API refuses to override Host (ADR-051, lab item 5)."
}

variable "access_log_retention_days" {
  type        = number
  default     = 7
  description = "Retention of the CloudWatch log group of the access logs. They hold source IPs (personal data, LOPDP): keep it short and do not raise it without a stated purpose."
  validation {
    condition     = contains([1, 3, 5, 7, 14, 30, 60, 90, 120, 150, 180, 365], var.access_log_retention_days)
    error_message = "access_log_retention_days must be a retention CloudWatch Logs accepts (1, 3, 5, 7, 14, 30, ...)."
  }
}
