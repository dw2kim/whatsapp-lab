# Docs

| Folder | What's in it |
| --- | --- |
| [`design/`](design/) | The system design we are implementing. Source of truth. |
| [`steps/`](steps/) | One short note per lab step: what we did, the numbers, three things to understand. |
| [`decisions/`](decisions/) | Short ADRs for choices between real alternatives: [0001 follow the framework](decisions/0001-follow-the-framework.md), [0002 Java + Spring Boot](decisions/0002-java-spring-boot.md). |
| [`deploy.md`](deploy.md) | Render, free plans: app + Postgres + Redis. |
| [`deploy-aws.md`](deploy-aws.md) | AWS with Terraform: ECS Fargate, RDS, ElastiCache, load balancer. |

## Design, in reading order

0. [Approach](design/00-approach.md): the framework, and which lab step covers which part
1. [Requirements](design/01-requirements.md)
2. [Core entities and data model](design/02-core-entities.md)
3. [API](design/03-api.md)
4. [High-level design](design/04-high-level-design.md)
5. [Deep dives](design/05-deep-dives.md)

Source: [Hello Interview, Design a Messaging App Like WhatsApp](https://www.hellointerview.com/learn/system-design/problem-breakdowns/whatsapp). These docs are our own summary and notes, not a copy.
