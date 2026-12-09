variable "region" {
  type    = string
  default = "us-east-1"
}

variable "admin_cidr" {
  type        = string
  description = "Your public IP as x.x.x.x/32: the only address allowed to use SSH."
}

variable "key_name" {
  type    = string
  default = "vockey"
}

variable "downloads_bucket" {
  type        = string
  description = "Name printed by ../../bootstrap-downloads.sh."
}

variable "public_host" {
  type        = string
  default     = ""
  description = "Domain with DNS A records to every load balancer address (output public_ips). Empty: sslip.io."
}
