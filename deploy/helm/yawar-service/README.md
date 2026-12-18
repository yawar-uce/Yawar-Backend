# yawar-service

Shared Helm chart for every Yawar service (YAW-13): one Deployment and one ClusterIP Service with probes on
`/health/live` and `/health/ready`, a hardened security context and the credentials from a Kubernetes Secret.
It is installed through the umbrella chart [`../yawar`](../yawar/README.md), once per service (dependency alias); the
values of each service are there. Standalone check:

```bash
helm lint deploy/helm/yawar-service --set image.repository=yawar/ms-donors --set image.tag=local
```
