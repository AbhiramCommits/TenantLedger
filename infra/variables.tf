variable "region" {
  description = "AWS region to deploy into."
  type        = string
  default     = "us-east-1"
}

variable "project" {
  description = "Project name used as a prefix for resources."
  type        = string
  default     = "tenantledger"
}

variable "environment" {
  description = "Environment name (dev/staging/prod)."
  type        = string
  default     = "dev"
}

variable "service_image" {
  description = "Container image URI for the service. Defaults to the created ECR repo at :latest."
  type        = string
  default     = ""
}

variable "container_port" {
  description = "Port the Spring Boot service listens on."
  type        = number
  default     = 8080
}

variable "desired_count" {
  description = "Number of ECS tasks to run."
  type        = number
  default     = 1
}

variable "task_cpu" {
  description = "Fargate task CPU units."
  type        = number
  default     = 512
}

variable "task_memory" {
  description = "Fargate task memory (MiB)."
  type        = number
  default     = 1024
}

variable "db_instance_class" {
  description = "RDS instance class."
  type        = string
  default     = "db.t4g.micro"
}

variable "db_name" {
  description = "Initial database name."
  type        = string
  default     = "tenantledger"
}

variable "db_username" {
  description = "RDS master username (migration owner)."
  type        = string
  default     = "tl"
}

variable "db_password" {
  description = "RDS master password. Provide via TF_VAR_db_password; never commit a real value."
  type        = string
  sensitive   = true
  default     = "change-me"
}

variable "app_db_username" {
  description = "Non-superuser runtime role created by V2__rls.sql."
  type        = string
  default     = "tenantledger_app"
}

variable "app_db_password" {
  description = "Runtime role password created by V2__rls.sql (local/dev default)."
  type        = string
  sensitive   = true
  default     = "tenantledger_app"
}
