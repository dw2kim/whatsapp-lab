# Deploy to AWS with Terraform

The same image on ECS Fargate (ARM), RDS PostgreSQL 17, ElastiCache Redis 7 and an
application load balancer, all in `infra/aws/`. Proven end to end in ticketmaster-lab
(2026-11-28): create 8 min, destroy 9 min, about $0.10 / hour.

## Cost

Idle still costs about **$0.10 / hour (~$70 / month)**: you pay for each piece existing, not
for visitors. No upfront fee. Check Billing -> **Credits** first (new accounts get credits).
**Destroy in the same sitting.**

## Before you start (once)

1. **Budget alert:** Billing and Cost Management -> Budgets -> Create budget -> template
   **Monthly cost budget**, `2`, your email. It only emails (hours late); it never stops
   anything.
2. **Not root:** IAM -> Users -> a user with `AdministratorAccess` -> Security credentials ->
   **Create access key** (CLI). **Never paste the key or secret anywhere.**
3. Tools (Mac, Terminal 2):

```bash
brew install awscli
```

```bash
brew tap hashicorp/tap
```

```bash
brew install hashicorp/tap/terraform
```

```bash
aws configure
```

   Key ID, secret, region `us-east-2`, output `json`. "Configure AWS skills and the AWS MCP
   server...?": `n`.

```bash
aws sts get-caller-identity
```

   Expected: an `Arn` ending in `user/<your-user>`, not `root`.

## Run it

Terminal 2, in this repo's folder (not your home folder), Docker Desktop running.

```bash
terraform -chdir=infra/aws init
```

```bash
terraform -chdir=infra/aws apply -target=aws_ecr_repository.app
```

Expected: `Plan: 1 to add` and a "Resource targeting" warning (expected). Type `yes`.

```bash
REPO=$(terraform -chdir=infra/aws output -raw ecr_repository_url)
```

```bash
aws ecr get-login-password --region us-east-2 | docker login --username AWS --password-stdin ${REPO%%/*}
```

```bash
docker build --platform linux/arm64 -t ${REPO}:latest .
```

**Braces matter:** in zsh `$REPO:latest` becomes `...repoatest` (`:l` lower-cases).

```bash
docker push ${REPO}:latest
```

```bash
terraform -chdir=infra/aws apply
```

Expected: `Plan: 28 to add`, about 8 minutes (RDS is slowest), then `app_url = "http://..."`.
Billing starts here. The app is healthy about 1.5 minutes later:

```bash
APP=$(terraform -chdir=infra/aws output -raw app_url)
```

```bash
curl -s $APP/actuator/health
```

Logs, if it stays `503`:

```bash
aws logs tail /ecs/lab --since 10m
```

## Delete everything

```bash
terraform -chdir=infra/aws destroy
```

Expected: `29 to destroy`, about 9 minutes, `Destroy complete! Resources: 29 destroyed.`
Then delete the access key (IAM -> Users -> Security credentials), unless you'll use it soon.

## Security

- No login on the app; HTTP only (HTTPS needs a domain).
- Postgres and Redis are in private subnets; each security group only accepts the layer in
  front of it (internet -> ALB :80 -> app :8080 -> Postgres :5432 / Redis :6379).
- The DB password lives in Secrets Manager; it is not in git or in the Terraform state.
- Never commit `terraform.tfstate`; do commit `.terraform.lock.hcl`.
