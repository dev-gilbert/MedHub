# ADR 0001: Start with a modular monolith

- Status: Accepted
- Date: 2026-12-14

## Context
MedHub needs strong transactional consistency across patient registration, encounters, orders and billing. The initial engineering team and operational footprint do not justify the deployment and distributed-systems overhead of microservices.

## Decision
Start with one deployable Spring Boot backend organized into explicit business modules. Modules own their domain behavior and persistence. Cross-module interaction uses application interfaces and domain events. Do not allow arbitrary cross-module table writes. Keep external integrations behind adapters.

## Consequences
- A simpler local and production operating model.
- ACID transactions for workflows that need them.
- Module boundaries and dependency rules must be enforced through code review and tests.
- Extract a service only when independent scaling, deployment, team ownership or isolation has a demonstrated benefit.
- The modular monolith is not permission to build a single unstructured application package.
