# Infrastructure for a single small server (OVHcloud, OpenTofu)

One VPS, its DNS records and a bucket for backups: the single-instance profile
([ADR-0021](https://github.com/turnbase-platform/turnbase/blob/master/docs/decisions/0021-deployment-profiles.md)) for
a small group of invited people. The production-oriented profile is the Helm chart in `../helm/turnbase/`; nothing here serves it.

> **Checked, never applied.** `tofu apply` places a paid order. The templates pass the provider's own schema and tests
> against a mock. That does not show that OVHcloud accepts the order.
>
> **Not a deployment yet.** The result is an empty machine. Setting it up, the Compose file for the internet and the deployment
> command are not built. The backup job and the restore are, in `../backup/`, and have never run against this bucket.

## Check

```bash
deploy/tofu/test/check.sh
```

It needs [OpenTofu](https://opentofu.org/docs/intro/install/) 1.9 or later, and no account. The pipeline runs the same script and holds no OVHcloud credentials.

## What it creates

| File | What |
|---|---|
| `server.tf` | One VPS-2 (4 vCores, 8 GB) with OVHcloud's weekly backup, paid monthly |
| `dns.tf` | `A` records: the platform's name, and a wildcard for the games on a second domain |
| `backup.tf` | A private, versioned bucket in another region. The copies of the database expire after 30 days. The server's credential can add and read them but not delete them |

On 2026-12-23 OVHcloud's catalogue for Ireland listed the server at €8.49 and the weekly backup at €0.50 a month, plus €0.007 per GB
of backups, all before VAT. The two domains are extra.

## Before the first apply

1. By hand, in OVHcloud's control panel: a default payment method, a Public Cloud project, and both domains with their DNS zones there. A
   new zone may come with `A` records for a parking page. Remove those for the names used here, or visitors reach either address.
2. Create an [API key](https://eu.api.ovh.com/createToken/) and set `OVH_APPLICATION_KEY`, `OVH_APPLICATION_SECRET` and `OVH_CONSUMER_KEY`. The provider's
   [guide](https://github.com/ovh/terraform-provider-ovh/blob/v2.27.0/docs/guides/order_consumer_key_access_rules.md) lists the routes that an order needs.
3. Set `TF_VAR_state_passphrase` to a long random value, and keep it in a password manager.
4. Copy `terraform.tfvars.example` to `terraform.tfvars` and fill it in.
5. Run `tofu init` and `tofu plan -out turnbase.tfplan`, read the plan, and only then `tofu apply turnbase.tfplan`.

OVHcloud sends the first password by email. An SSH key cannot be part of the order: the provider then also wants an image
identifier, which OVHcloud lists only for a server that exists.

## Things to know

- **The state file is the only record of what belongs to this setup.** It is encrypted and git ignores it. Keep a copy of it somewhere else.
- **The server and the bucket cannot be destroyed from here.** Changing `server` after the order is refused for the same reason, except its name: the provider would
  order a new machine and end the old one. Resize in the control panel.
- **IPv4 only**, until a proxy is shown to pass on IPv6 client addresses.
