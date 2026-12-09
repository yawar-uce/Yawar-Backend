# deploy/keycloak

Keycloak realm configuration as code (YAW-31, EP-07 RF-01..RF-06), applied with
[keycloak-config-cli](https://github.com/adorsys/keycloak-config-cli) `6.6.0-26.8.1` (built for Keycloak 26.8).
The import is idempotent: editing a file and re-running it updates the realm in place. Every import (compose and
Helm) runs `import.sh`, which then clears Keycloak's user cache with the same administrator.

| File | Realm | Web app (`KC_WEB_URL`) | Email |
|---|---|---|---|
| `realms/yawar-dev.yaml` | `yawar-dev` | `http://localhost:5173` | Mailpit (local) |
| `realms/yawar-qa.yaml` | `yawar-qa` | `https://yawar-qa-<ip>.sslip.io` (QA Secret / Helm values) | Mailpit (in-cluster) |
| `realms/yawar-production.yaml` | `yawar-production` | public HTTPS URL (`KC_WEB_URL`, production values) | `smtp.gmail.com:587`, STARTTLS + auth (Secret `keycloak-smtp`) |

## What the realm defines
- **Sign-up and login:** self-registration with email as username, email verification, password reset,
  brute-force protection, password policy `length(10) and notUsername and notEmail and passwordHistory(3)`
  (Keycloak hashes with Argon2, RNF-01), access tokens of 5 minutes, Spanish UI (`es`, with `en`).
- **Privacy consent (LOPDP):** user-profile attribute `privacy_consent` (option `accepted`), required for users.
  The sign-up form refuses the registration without it, and Google users are asked for it in "review profile".
  The access token carries it as claim `privacy_consent`. Keycloak only gates sign-up: **ms-donors is the
  system of record** for consents (purpose, policy version, timestamp) and revocations, recording the consent
  when it first sees the claim on `GET /donors/me` (YAW-37/38) without calling Keycloak (C-02).
- **Sign-up messages (HU-01):** a repeated email answers "Este correo ya está registrado. Inicia sesión o recupera tu
  contraseña." (`emailExistsMessage`/`usernameExistsMessage`) and a missing consent "Necesitamos tu consentimiento para tratar
  tus datos (LOPDP) y crear tu cuenta." (`error-user-attribute-required`, `privacyConsentRequired`), each also in English.
  They are the realm `messageBundles` (keycloak-config-cli does not update `localizationTexts` of an existing realm).
- **Data minimization:** only email, password and consent are required; first and last name are optional.
- **Roles:** `donor, recruitment, logistics, hospital, administrator, auditor` and `agent` (AI agent service
  role). Every new user gets **only** `donor` (default role); staff roles are assigned by an administrator.
- **Client `yawar-web`:** public, Authorization Code + **PKCE S256** only (no implicit, no password grant, no
  offline tokens), exact redirect URIs `KC_WEB_URL/callback` and `KC_WEB_URL/silent-check-sso.html` (the web
  app must use them, YAW-35), `fullScopeAllowed: false` with explicit role scope mappings (never `agent`), and
  audience `yawar-api` in access tokens. Roles are in `realm_access.roles`; `sub`, `email`, `email_verified`
  are present (API Gateway YAW-33, ms-donors YAW-37).
- **Client `yawar-desktop` (YAW-220):** the same settings, scopes, mappers and role scope mappings as `yawar-web`,
  with the fixed redirect URIs `http://localhost:5180/callback` and `/silent-check-sso.html` in every realm (the
  desktop app serves the web build on that loopback port). The CORS origins of the API Gateway must allow
  `http://localhost:5180` (the local defaults do; qa and production add it in their configuration).
- **Client `yawar-mobile` (YAW-221):** the same again for the Android app, whose WebView serves the web build on
  `http://localhost`: redirect URIs `http://localhost/callback` and `/silent-check-sso.html` in every realm. The CORS
  origins of the API Gateway must allow `http://localhost` (the local defaults do; qa and production add it).
  **Accepted risk:** because those URIs have no port, Keycloak accepts the redirect on **any** `localhost` port
  (loopback rule for native apps), so another program on the device could request tokens with a browser session of
  the user. The app's WebView needs `http://localhost`; a hostname of its own would remove the risk (follow-up).
- **Google (HU-02):** identity provider `google`, disabled until `KC_GOOGLE_ENABLED=true`; client id and secret
  only from the environment (`deploy/local/.env` locally, a Kubernetes Secret in qa), `trustEmail: true`, first
  and last name from Google's `given_name`/`family_name` (default mappers of the Google provider). Its login runs
  the custom flow `yawar-first-broker-login` (see "Google sign-in flow").

- **Staff from Active Directory (HU-32, ADR-042):** LDAP provider `yawar-ad`, see "Staff accounts from Active Directory".

- **Account deletion (HU-05):** ms-donors deletes the donor's user, see "Account deletion".

## Password recovery (HU-35)
The login page of every app links to "Forgot password" (`resetPasswordAllowed`). The user types the email and
Keycloak mails a link that **works once** and **expires after 30 minutes** (realm attribute
`actionTokenGeneratedByUserLifespan.reset-credentials: "1800"`; the other emails keep the Keycloak lifespans). The
page answers the same whether the email has an account or not, and the new password follows the password policy.

The email goes to Mailpit in local and qa, and through Gmail in production (see "Production email"). Staff
passwords are not recovered here: they are changed in Active Directory.

## QA and production (Kubernetes)
The chart [`deploy/helm/yawar`](../helm/yawar/README.md) (YAW-219) runs Keycloak behind the Ingress on
`https://<host>/auth` and the Job `keycloak-config`, which applies `realms/yawar-<env>.yaml` after every install and
upgrade. The API Gateway and ms-donors use the issuer `https://<host>/auth/realms/yawar-<env>`.

## Production email (pending deployment, YAW-29)
`realms/yawar-production.yaml` has the settings of the QA realm with its own name, default role and email: a change to
the realm goes into all three files. It sends real mail through `smtp.gmail.com:587` with STARTTLS and authentication
(`ssl` stays `false`: it means implicit TLS, port 465). The QA realm keeps the in-cluster Mailpit; never give it these
values (n8n in QA does send real email, with its own Secret).

All five values come from the Kubernetes Secret `keycloak-smtp` (namespace `yawar-production`). The password is never
committed: not in a realm file, Helm values, a manifest or an `.env` file.

| Key | Value |
|---|---|
| `KC_SMTP_HOST` | `smtp.gmail.com` |
| `KC_SMTP_PORT` | `587` |
| `KC_SMTP_FROM` | sender address: the Gmail account itself or one of its verified "Send mail as" addresses |
| `KC_SMTP_USER` | full Gmail address |
| `KC_SMTP_PASSWORD` | Google **app password** (16 letters, typed without spaces), not the account password |

### Create the Secret
1. In the sending Google account turn on 2-Step Verification and create an app password
   (https://myaccount.google.com/apppasswords).
2. In bash, check that `kubectl config current-context` is the **production** cluster, then:

```bash
kubectl create namespace yawar-production   # only if it does not exist yet
read -rp 'Gmail address: ' SMTP_USER
read -rsp 'App password (16 letters, no spaces): ' SMTP_PASSWORD; echo
printf '%s' "$SMTP_PASSWORD" | kubectl -n yawar-production create secret generic keycloak-smtp \
  --from-literal=KC_SMTP_HOST=smtp.gmail.com \
  --from-literal=KC_SMTP_PORT=587 \
  --from-literal=KC_SMTP_FROM="$SMTP_USER" \
  --from-literal=KC_SMTP_USER="$SMTP_USER" \
  --from-file=KC_SMTP_PASSWORD=/dev/stdin
unset SMTP_PASSWORD
```

The password is not echoed, does not enter the shell history and is not a command-line argument.
`kubectl -n yawar-production describe secret keycloak-smtp` lists the keys and their sizes without showing the values
(`KC_SMTP_PASSWORD` must be 16 bytes).

`SMTP_USER=… SMTP_PASSWORD=… deploy/helm/yawar/create-secrets.sh production` creates or replaces the same Secret (and
`n8n-smtp`, the [email of n8n](../n8n/README.md#email)).

### Use by the config Job
keycloak-config-cli reads the values when it imports the realm: `values-prod.yaml` gives the Secret to the Job
(`keycloak.config.smtpSecret`), which runs with `IMPORT_CACHE_ENABLED=false`, otherwise a new password would be
ignored while the realm file is unchanged.

- A missing key stops the import: `Cannot resolve variable 'env:KC_SMTP_PASSWORD'`.
- Values are substituted into double-quoted YAML strings, so they must not contain `"` or `\`.
- **Rotate the password:** replace the Secret (script above) and run `helm upgrade` again.
- **Check:** register a test account with a mailbox you control and confirm that the verification email arrives.

## Local use
```bash
make up                          # starts Keycloak and applies realms/yawar-dev.yaml (container keycloak-config)
make keycloak-import             # re-apply after editing the file (REALM=yawar-qa to try the qa file locally)
make keycloak-check              # 121 checks: settings, roles, PKCE login, token claims, sign-up with/without
                                 # consent, verification email, password reset, Google flow, deletion service account
make up PROFILE=idp-mock         # OIDC stub for the Google checks (they are skipped when it is not running)
```
Admin console: http://localhost:8080/admin (`KEYCLOAK_ADMIN_USER` / `KEYCLOAK_ADMIN_PASSWORD`), realm `yawar-dev`.
Login page: http://localhost:8080/realms/yawar-dev/account. Verification emails: http://localhost:8025.

## Account deletion (YAW-41, HU-05)
Donors delete their account with `DELETE /api/v1/donors/me`: ms-donors anonymizes the data and then deletes the
Keycloak user of the token's `sub` with the Admin API (ADR-047). Keycloak offers no self-deletion: the action
`delete_account` is disabled and `delete-account` is not a default role. The apps only call the API and then log out.

**Service account** (client `ms-donors`, confidential, client credentials only):
- Secret: `DONORS_KEYCLOAK_CLIENT_SECRET`, the same value for the realm import and for ms-donors.
- No `realm-management` role. Default client scope `kc-admin-api` (without it the Admin API answers 401).
- It reads any user and manages only donors: members of `yawar-donors` outside `yawar-protected`. AD accounts and
  accounts given a staff, `GG-YAW-*` or `realm-management` role are out of its reach, and so are realm-wide operations
  (ADR-047, "What the service account reaches"). **Not covered:** privileges from other composite roles, from other
  clients' roles or inherited from a group.
- `import.sh` creates or restores, after every import, the permissions `ms-donors-users` (view), `ms-donors-donors` and
  the negative `ms-donors-protected` of the client `admin-permissions`, and the workflows `yawar-join-donors` and
  `yawar-protect-staff`. keycloak-config-cli cannot write them, hence the Admin API calls. Any failure fails the import.
  It reduces the permission on all users to `view` before anything else and adds the missing accounts to both groups on
  every run. On the first run after the upgrade, **deletions answer 403 until it finishes**. It fails if AD accepts
  connections but does not answer (verified; with AD stopped it succeeds): run it again once AD answers.
- **A leaked secret can still take over donor accounts** (ADR-047, "Risk accepted"): rotating is not enough, also check
  their identity links, credentials, emails and sessions.
- **Creating a staff account in Keycloak:** a new account, with the role given to the user itself (not through a group or
  composite role); check that it joined `yawar-protected`. Add by hand any account privileged in a way not covered above.
  After the upgrade, check the existing accounts for identity links, passwords and emails nobody expects. Both are
  detailed in ADR-047.
- **Rotating it:** change the value, run the import and restart ms-donors. Locally the import skips an unchanged realm
  file: `docker compose --env-file deploy/local/.env -f deploy/local/docker-compose.yml run --rm -e
  IMPORT_CACHE_ENABLED=false keycloak-config`, then `make up PROFILE=platform`. In qa and production see
  [docs/DEPLOYMENT.md](../../docs/DEPLOYMENT.md).

**Active Directory accounts** cannot be deleted: their tokens carry a staff role and no `donor`, ms-donors refuses any
account with a federation link, and Keycloak refuses its service account. `make keycloak-check` and
`make ad-federation-check` attack with that account every change and the deletion of staff and AD accounts, and check
that donors can still be deleted. The attacks on AD accounts run only with `--intrusive`, which the make target passes
and the check on qa does not: there only what Keycloak answers about those accounts is read.

## Staff accounts from Active Directory (YAW-32)
The realm federates the Samba AD `yawar.lab` (`deploy/ad/`) as the LDAP provider `yawar-ad`: vendor `ad`, **READ_ONLY**
(Keycloak never writes to AD; passwords are changed in AD), LDAPS, users of `OU=Personal,OU=Yawar`, imported on first
login or sync (`sAMAccountName` = username, `objectGUID` = id, `trustEmail`, no registration sync).
- **Roles (RF-04, RF-05):** the role mapper `staff roles` reads the groups `(cn=GG-YAW-*)` of `OU=Grupos` as realm roles
  `GG-YAW-<X>`, each a composite of the Yawar role (`ADMINISTRATOR→administrator`, `AUDITOR→auditor`,
  `RECRUITMENT→recruitment`, `LOGISTICS→logistics`, `HOSPITAL→hospital`). Tokens carry the Yawar role only: the `GG-YAW-*`
  roles are outside the scope mappings of `yawar-web`.
- **Site:** `physicalDeliveryOfficeName` → user attribute `site` (read-only mapper, always read from AD) → claim `site`
  in the access token of `yawar-web` (e.g. `quito-hcam`); `site` is declared in the user profile as admin-only.
- **Disabled accounts:** the `MSAD account controls` mapper reads `userAccountControl`; a disabled AD user cannot sign in
  (and can again when re-enabled).
- **Bind account:** the read-only `svc.keycloak` (created by `make ad-seed`, in `OU=Servicios`, outside `usersDn`, member of
  no group); its password is `SVC_KEYCLOAK` in `deploy/ad/.secrets/passwords.env`. **A read-only bind account is a hard
  requirement:** with an `LDAP_ONLY` role mapper, a role change made in Keycloak is an attempt to write it to AD, and
  only the missing permission stops it.
- **No default roles (YAW-41):** the role mapper is `LDAP_ONLY`, so the realm roles of an AD account come only from its
  AD groups: no `donor`, no `uma_authorization`, no `account` roles (the account console is not for staff), and the gateway
  and ms-donors refuse them on donor endpoints. Nothing is written to AD (read-only bind account); give AD users their
  roles through AD groups, not in Keycloak. Staff tokens have no `privacy_consent` claim.

Variables (`deploy/local/.env`, all passed to `keycloak-config`): `KC_AD_ENABLED` (`false` imports the realm with the
provider off), `KC_AD_URL` (default `ldaps://samba-ad:636`), `KC_AD_BIND_DN`, `KC_AD_BIND_PASSWORD`. In qa they come from the
Kubernetes Secret / Helm values of the config Job and point to the qa directory; the realm files do not change.

```bash
make up PROFILE=ad && make ad-seed && make ad-cert   # AD, users + svc.keycloak, lab CA -> deploy/ad/ca/ad-ca.pem
# set KC_AD_ENABLED=true and KC_AD_BIND_PASSWORD (value of SVC_KEYCLOAK) in deploy/local/.env
make up PROFILE=ad                                   # recreates Keycloak so it trusts the CA
make keycloak-import                                 # applies the realm with the provider enabled
make ad-federation-check                             # 29 checks (below)
make token USER=yw.recruit01                         # decoded claims (roles, site, aud); never the token or password
```
**Truststore:** `deploy/ad/ca/` is mounted read-only into Keycloak (`KC_TRUSTSTORE_PATHS=/opt/keycloak/ad-ca`, every PEM
in the directory). It is a directory, not a single file, so Keycloak starts the same before `make ad-cert` has run (empty
directory, no extra CA); only the federation fails to connect until the CA is there and Keycloak is restarted. The file is
git-ignored. In qa the CA of the real directory goes into a ConfigMap mounted at the same path.

`make ad-federation-check` verifies: provider and mappers present, READ_ONLY, LDAPS with the truststore, full sync
(10 users), each of the 10 users gets exactly its role (no `donor`) and site, none of them can delete
its account, ms-donors sees their federation link and may manage none of them (locally also tried: every change, new AD
accounts, the provider switched off), `hu32_sc1_logistics_user_has_logistics_role_and_site`
(role `logistics`, `site`, no `administrator`), no `GG-YAW-*` in the token, a disabled AD account cannot sign in
(`yw.hospital02` is disabled with `samba-tool` and always re-enabled), the password and profile cannot be changed from
Keycloak. `make token` uses the same PKCE browser flow as the web app; no client enables direct access grants.

## Enabling Google sign-in
1. Google Cloud Console → APIs & Services → Credentials → OAuth client ID → *Web application*.
2. Authorized redirect URI: `http://localhost:8080/realms/yawar-dev/broker/google/endpoint`
   (qa: `https://yawar-qa-<ip>.sslip.io/auth/realms/yawar-qa/broker/google/endpoint`).
3. In `deploy/local/.env` (never in Git): `KC_GOOGLE_ENABLED=true`, `KC_GOOGLE_CLIENT_ID=…`,
   `KC_GOOGLE_CLIENT_SECRET=…`, then `make keycloak-import`.

Without `KC_GOOGLE_ENABLED=true` the Google button is hidden and the provider is inert.

## Google sign-in flow (`yawar-first-broker-login`)
```
review profile (update.profile.on.first.login = missing)        REQUIRED
user creation or linking                                         REQUIRED
  create user if unique                                          ALTERNATIVE  new email: user + donor role
  handle existing account: re-authenticate with the password     ALTERNATIVE  existing email: link after login
```
- **HU-02 sc.1 (new user):** the account is created with Google's name and email (`emailVerified` is true because of
  `trustEmail`) and the default role `donor`. Keycloak shows "review profile" prefilled from Google; the only thing
  missing, and the only thing the user must do, is to tick the privacy-consent checkbox (the documented exception,
  ADR-046). Nothing else is requested. Google users have no password; they can use "forgot password" later.
- **HU-02 sc.2 (existing email):** the Google login is linked to the existing user, never duplicated
  (`duplicateEmailsAllowed: false`), after that account's password is entered once. The access token then carries
  `idp=google`, which ms-donors maps to `registrationSource=GOOGLE` for new donors only.

### Account linking and takeover
Linking by email without proof is the classic account-takeover hole: an attacker registers `victim@gmail.com` with
their own password (unverified), the victim later signs in with Google, and an automatic link would leave the
attacker's password working on the victim's linked account. Safe automatic linking would need to know that the
existing account's email is verified, but Keycloak 26.8 has no built-in condition for that (`conditional-user-attribute`
cannot read `emailVerified`; it was tried and matches nothing), and the stock "Verify existing account by email"
adds no proof beyond Google's own verified email while leaving the attacker's password intact. So the flow never
auto-links: `idp-username-password-form` requires the password of the existing account. The victim does not know the
attacker's password, so nothing is linked; the legitimate owner (who set the password) links in one step. A wrong
password links nothing (checked by `hu02_sc2b_unverified_existing_account_is_not_auto_linked`). If silent linking of
verified accounts is wanted later, it needs a small custom authenticator (Keycloak SPI) and a new ADR.

### Enabling Google sign-in (Google Cloud Console)
1. APIs & Services, OAuth consent screen: external, scopes `openid`, `email`, `profile`.
2. Credentials, Create credentials, OAuth client ID, type *Web application*.
3. Authorized redirect URIs: `http://localhost:8080/realms/yawar-dev/broker/google/endpoint` (local) and
   `https://yawar-qa-<ip>.sslip.io/auth/realms/yawar-qa/broker/google/endpoint` (qa, one client or one per environment).
4. Local: put `KC_GOOGLE_ENABLED=true`, `KC_GOOGLE_CLIENT_ID`, `KC_GOOGLE_CLIENT_SECRET` in `deploy/local/.env`
   (ignored by Git), then `make keycloak-import`. qa: the same three values in the Keycloak Kubernetes Secret.

### Testing without Google
`make up PROFILE=idp-mock` starts `ghcr.io/navikt/mock-oauth2-server:3.0.1` (test only, port 8099). `make keycloak-check`
creates through the admin API an OIDC provider `google-test` with the same flow and `trustEmail`, signs in typing the
claims into the stub's form, and deletes the provider and the users afterwards (the realm files stay clean).
Checks: `hu02_sc1_*` (account created from the claims, consent only, role donor, token with `idp`),
`hu02_sc2_*` (existing account linked once, one user) and `hu02_sc2b_*` (unverified account not auto-linked).

### Manual checklist with real Google (once the client exists)
- [ ] New Google account: sign in, tick the consent, land in the web app; the user in the admin console has Google's
      name, verified email, role `donor` and a Google federated identity; `GET /donors/me` creates the donor with
      `registrationSource=GOOGLE`.
- [ ] Email registered earlier with a password: sign in with Google, enter the password, one user with the link.
- [ ] Same Google account again: straight in, no consent or password prompt.
- [ ] Not ticking the consent: the account is not created.
