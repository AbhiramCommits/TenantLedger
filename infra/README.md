# TenantLedger infrastructure (plan-only)

Terraform for running TenantLedger on AWS:

- **ECR** repository for the service image.
- **RDS Postgres 16** in the default VPC subnets.
- **ECS Fargate** cluster, task definition and service (image pulled from ECR).
- **ALB** targeting the task on port 8080 with an `/actuator/health` health check.
- **Security groups**: the DB SG accepts 5432 *only* from the ECS task SG; the task
  SG accepts 8080 *only* from the ALB SG.
- **SSM Parameter Store** for `DB_URL`, `DB_USER`, `DB_PASSWORD`, `FLYWAY_USER`
  and `FLYWAY_PASSWORD` (passwords stored as `SecureString`), injected into the
  container via `secrets`.

This module uses data sources on the **default VPC** so it needs no VPC inputs.

## Usage

```bash
cd infra
terraform init -backend=false
terraform validate
terraform fmt -check
```

> This module is plan-only in this repository. Never run `terraform apply`
> without reviewing a plan first and configuring a remote backend.

To actually deploy, build and push the image, then apply with an explicit image:

```bash
aws ecr get-login-password | docker login --username AWS --password-stdin <account>.dkr.ecr.<region>.amazonaws.com
docker build -t <ecr_repository_url>:latest .
docker push <ecr_repository_url>:latest
terraform apply -var="service_image=<ecr_repository_url>:latest" -var="db_password=<secret>"
```

Database credentials are supplied through `TF_VAR_db_password` (and
`TF_VAR_app_db_password`) rather than hard-coded values.
