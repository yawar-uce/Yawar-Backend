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

- **Account deletion (HU-05):** donors delete their own account, see "Account deletion".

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
make keycloak-check              # 99 checks: settings, roles, PKCE login, token claims, sign-up with/without
                                  # consent, verification email, password reset, Google flow, account deletion (fictional users)
make up PROFILE=idp-mock         # OIDC stub for the Google checks (they are skipped when it is not running)
```
Admin console: http://localhost:8080/admin (`KEYCLOAK_ADMIN_USER` / `KEYCLOAK_ADMIN_PASSWORD`), realm `yawar-dev`.
Login page: http://localhost:8080/realms/yawar-dev/account. Verification emails: http://localhost:8025.

## Account deletion (YAW-41, HU-05)
Donors delete their own Keycloak account with Keycloak's `delete_account` action. No service holds admin credentials.

**URL for the web app** (a normal authorization request with PKCE plus `kc_action`):
```
<keycloak>/realms/yawar-<env>/protocol/openid-connect/auth?client_id=yawar-web&response_type=code&scope=openid
  &redirect_uri=<KC_WEB_URL>/callback&state=...&code_challenge=...&code_challenge_method=S256&kc_action=delete_account
```
(`<keycloak>` is `http://localhost:8080` locally and `https://<host>/auth` in qa and production; the desktop and mobile
apps use their own `client_id` and `redirect_uri`.) Do not add `prompt` or `kc_idp_hint`.

| Outcome | What the app gets |
|---|---|
| Deleted | **No redirect**: Keycloak shows "Usuario eliminado con éxito" with a link to the app's root; its refresh token stops working |
| Cancelled | `redirect_uri?...&kc_action=delete_account&kc_action_status=cancelled&code=...` |
| Not a donor account | Keycloak error page "No tiene suficientes permisos para eliminar su propia cuenta" |

**Order in the client** (Keycloak tells no service, so the app drives both steps):
1. The user types their email to confirm (checked by the app / ms-donors; Google accounts have no password).
2. `DELETE /api/v1/donors/me` anonymizes the donor data (HU-05 sc.1).
3. Only then the app opens the `kc_action=delete_account` URL. If the user cancels there (`kc_action_status=cancelled`),
   the app logs out without calling the API again.

An access token issued before the deletion stays valid until it expires (5 minutes at most).

**What is deleted:** the whole Keycloak user, including its Google link. The Google account itself is untouched. Signing
in with Google again is a first sign-up: consent asked again, new user id (`sub`), only the default roles, nothing of the
old account, and no relation to the anonymized donor.

**Who can** (the account role `delete-account`, part of the realm default roles):
- Self-registered and Google accounts, also the ones that existed before this change.
- **Not AD accounts:** the `staff roles` mapper is `LDAP_ONLY`, so their realm roles come only from their AD groups and
  the default roles do not apply to them, including accounts imported or signed in before this change (the user cache
  is cleared after the import). A grant of `delete-account` made in Keycloak is **not** covered, see "Before deploying".
- **Known limit, staff accounts must come from AD (ADR-042).** An account created in Keycloak and then given a staff
  role keeps the default roles, so it can still delete itself unless they are removed: remove its role `default-roles-yawar-<env>` when you create it. Nothing
  enforces this. Do not automate it with a Keycloak workflow on `user-role-granted`: it also fires while an AD user is
  imported and leaves that account without its federation link (observed with Keycloak 26.8.2).

**Before deploying this over an existing realm**, check in the admin console or API that nothing was granted by hand:
- `delete-account` granted to an AD user, directly or through a group, lets that account delete itself:
  `GET /admin/realms/<realm>/clients/<id of account>/roles/delete-account/users` and `.../groups` must both be empty.
- Realm roles granted in Keycloak to AD users stop applying with `LDAP_ONLY`: for each AD user,
  `GET /admin/realms/<realm>/users/<id>/role-mappings/realm` should list only `default-roles-<realm>` and `GG-YAW-*`.
  Anything else has to become an AD group membership first.

**Signing in again:** Keycloak asks for it even with an open session (only a sign-in made in the same second counts).
With a password account that means typing the password. An account registered with Google has no password: the user
presses the Google button and Keycloak sends them to Google.
- Google, not Keycloak, decides whether to ask for the password there. Keycloak sends no `prompt` or `max_age`, so with a
  Google session open in that browser the user can return without typing anything.
- If the user picks **another** Google account, Keycloak switches to it (creating it after the consent if it is new) and
  the confirmation page then deletes **that** account, not the first one. The page does not name the account.

`make keycloak-check` drives these pages for a password account, an account without the default roles and an account without
password registered through a throwaway Keycloak realm that stands in for Google (same flow and settings as `google`);
`make ad-federation-check` does it for the 10 AD accounts. The stand-in does not prove how real Google behaves.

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
make ad-federation-check                             # 20 checks (below)
make token USER=yw.recruit01                         # decoded claims (roles, site, aud); never the token or password
```
**Truststore:** `deploy/ad/ca/` is mounted read-only into Keycloak (`KC_TRUSTSTORE_PATHS=/opt/keycloak/ad-ca`, every PEM
in the directory). It is a directory, not a single file, so Keycloak starts the same before `make ad-cert` has run (empty
directory, no extra CA); only the federation fails to connect until the CA is there and Keycloak is restarted. The file is
git-ignored. In qa the CA of the real directory goes into a ConfigMap mounted at the same path.

`make ad-federation-check` verifies: provider and mappers present, READ_ONLY, LDAPS with the truststore, full sync
(10 users), each of the 10 users gets exactly its role (no `donor`) and site, none of them can delete
its account, `hu32_sc1_logistics_user_has_logistics_role_and_site`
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
