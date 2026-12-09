#!/usr/bin/env python3
"""Checks of the Active Directory federation of the realm (YAW-32, HU-32), against a running Keycloak and Samba AD.

Usage:  python3 -I deploy/keycloak/test_federation.py check [--intrusive]  (make ad-federation-check passes it)
        python3 -I deploy/keycloak/test_federation.py token <user>  (make token USER=yw.recruit01)
Needs: `make up PROFILE=ad`, `make ad-seed`, `make ad-cert`, the realm imported with KC_AD_ENABLED=true.
Env:   same as test_realm.py (KC_URL, KC_REALM, KC_WEB_URL, KEYCLOAK_ADMIN_USER / KEYCLOAK_ADMIN_PASSWORD).
`check` disables yw.hospital02 in AD for a moment (samba-tool in the container) and always enables it again.
`--intrusive` (local stack only, not qa) also tries to change and delete the AD accounts with the ms-donors service
account, switches the AD provider off for a moment and creates two temporary AD users that it deletes.
`token` signs in with the browser flow (Authorization Code + PKCE S256, like the web app) and prints the DECODED
claims; the raw token and the password are never printed. Passwords come from deploy/ad/.secrets/passwords.env.
Exit code 0 when every check passes.
"""
import importlib.util
import json
import pathlib
import os
import shlex
import subprocess
import sys
import urllib.parse

ROOT = pathlib.Path(__file__).resolve().parents[2]
# Reuse the helpers (HTTP, PKCE, admin API) of the realm checks; that file only runs its checks as a script.
_spec = importlib.util.spec_from_file_location("test_realm", ROOT / "deploy/keycloak/test_realm.py")
tr = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(tr)

PROVIDER = "yawar-ad"
STAFF_ROLES = ["recruitment", "logistics", "hospital", "administrator", "auditor"]
DISABLE_USER = "yw.hospital02"
TOKEN_URL = f"{tr.KC}/realms/{tr.REALM}/protocol/openid-connect/token"


def staff():
    """users.csv: user -> (role, site). The group name is the Yawar role in upper case."""
    out = {}
    for line in (ROOT / "deploy/ad/users.csv").read_text().splitlines():
        if line.strip() and not line.startswith("#"):
            user, group, _given, _sn, site = line.split(";")
            out[user] = (group.lower(), site)
    return out


def password(user):
    key = user.replace(".", "_").upper() + "="
    # AD_PASSWORDS_FILE: the file of another environment (Kubernetes, deploy/aws/node-verify-ad.sh).
    passwords = pathlib.Path(os.environ.get("AD_PASSWORDS_FILE") or ROOT / "deploy/ad/.secrets/passwords.env")
    for line in passwords.read_text().splitlines():
        if line.startswith(key):
            return line.split("=", 1)[1]
    sys.exit(f"no password for {user} in deploy/ad/.secrets/passwords.env (run make ad-seed)")


def sign_in(user, pw):
    """Browser flow with PKCE. Returns (claims or None, error text of the login page)."""
    follow, no_follow = tr.browser()
    verifier, challenge = tr.pkce_pair()
    _, _, page = tr.request(tr.auth_url(challenge), opener=follow)
    action = tr.form_action(page)
    if not action:
        return None, "no login form"
    status, headers, body = tr.request(action, {"username": user, "password": pw}, opener=no_follow)
    location = headers.get("Location", "")
    code = urllib.parse.parse_qs(urllib.parse.urlparse(location).query).get("code", [None])[0]
    if status != 302 or not code:
        return None, tr.html.unescape(tr.re.sub(r"\s+", " ", tr.re.sub(r"<[^>]+>", " ", body))).strip()[:160]
    status, _, body = tr.request(TOKEN_URL, {
        "grant_type": "authorization_code", "client_id": tr.CLIENT, "code": code,
        "redirect_uri": tr.REDIRECT, "code_verifier": verifier})
    if status != 200:
        return None, f"token endpoint {status}"
    return tr.jwt_claims(json.loads(body)["access_token"]), ""


def samba(*args):
    # AD_SAMBA_CMD: how to run samba-tool outside the local compose stack, e.g. "kubectl ... exec ... -- samba-tool".
    command = shlex.split(os.environ.get("AD_SAMBA_CMD", "")) or [
        "docker", "compose", "--env-file", str(ROOT / "deploy/local/.env"), "-f",
        str(ROOT / "deploy/local/docker-compose.yml"), "exec", "-T", "samba-ad", "samba-tool"]
    cmd = [*command, *args]
    return subprocess.run(cmd, capture_output=True, text=True, timeout=60, cwd=ROOT).returncode == 0


def staff_roles(claims):
    return sorted(set(claims["realm_access"]["roles"]) & set(STAFF_ROLES))


def local_user(token, username):
    users = tr.admin(f"/users?username={urllib.parse.quote(username)}&exact=true", token)[2]
    return users[0] if users else None


def provider_checks(token):
    _, _, comps = tr.admin("/components?type=org.keycloak.storage.UserStorageProvider", token)
    ad = next((c for c in comps if c["name"] == PROVIDER), None)
    check = tr.check
    check("federation provider yawar-ad present", ad is not None)
    if not ad:
        return None
    cfg = {k: (v[0] if v else "") for k, v in ad["config"].items()}
    check("provider is LDAP vendor ad, READ_ONLY, import on, no registration sync",
          cfg.get("vendor") == "ad" and cfg.get("editMode") == "READ_ONLY" and cfg.get("importEnabled") == "true"
          and cfg.get("syncRegistrations") == "false", cfg.get("editMode"))
    check("provider enabled (KC_AD_ENABLED=true)", cfg.get("enabled") == "true", cfg.get("enabled"))
    check("LDAPS with the Keycloak truststore", cfg.get("connectionUrl", "").startswith("ldaps://")
          and cfg.get("useTruststoreSpi") == "always", cfg.get("connectionUrl"))
    check("bind secret not exposed by the admin API", cfg.get("bindCredential") in ("**********", ""))
    _, _, mappers = tr.admin(f"/components?parent={ad['id']}", token)
    names = {m["name"]: m for m in mappers}
    check("mappers: username, names, email, site, MSAD account controls, staff roles",
          {"username", "first name", "last name", "email", "site", "MSAD account controls", "staff roles"} <= set(names),
          sorted(names))
    site = (names.get("site") or {}).get("config", {})
    check("site mapper reads physicalDeliveryOfficeName, read-only",
          site.get("ldap.attribute") == ["physicalDeliveryOfficeName"] and site.get("read.only") == ["true"])
    roles = (names.get("staff roles") or {}).get("config", {})
    check("role mapper reads GG-YAW-* groups under OU=Grupos, LDAP_ONLY (no default roles, YAW-41)",
          roles.get("roles.ldap.filter") == ["(cn=GG-YAW-*)"] and roles.get("mode") == ["LDAP_ONLY"]
          and roles.get("roles.dn", [""])[0].startswith("OU=Grupos"))
    return ad


def sync_check(token, ad):
    status, _, res = tr.admin(f"/user-storage/{ad['id']}/sync?action=triggerFullSync", token, "POST")
    users = staff()
    imported = 0
    for user in users:
        local = local_user(token, user)
        # The list endpoint omits federationLink; the single-user representation has it.
        full = tr.admin(f"/users/{local['id']}", token)[2] if local else {}
        imported += full.get("federationLink") == ad["id"]
    synced = (res.get("added", 0) + res.get("updated", 0)) if isinstance(res, dict) else 0
    tr.check("full sync imports the 10 staff users", status == 200 and res.get("failed") == 0 and synced == len(users) == imported == 10,
             f"status={status} result={res} federated={imported}")


def role_checks(token):
    rows = staff()
    ok = no_consent = 0
    for user, (role, site) in rows.items():
        claims, err = sign_in(user, password(user))
        no_consent += claims is not None and "privacy_consent" not in claims
        good = claims is not None and staff_roles(claims) == [role] and claims.get("site") == site \
            and "donor" not in claims["realm_access"]["roles"]
        ok += good
        if not good:
            print(f"      {user}: roles={staff_roles(claims) if claims else None} site={claims.get('site') if claims else None} {err}")
    tr.check(f"each staff user gets exactly its role and site ({ok}/{len(rows)})", ok == len(rows))

    claims, _ = sign_in("yw.logistics01", password("yw.logistics01"))
    roles = set(claims["realm_access"]["roles"]) if claims else set()
    tr.check("hu32_sc1_logistics_user_has_logistics_role_and_site",
             claims is not None and "logistics" in roles and "administrator" not in roles
             and claims.get("site") == "quito-hcam" and "yawar-api" in (claims.get("aud") if isinstance(claims.get("aud"), list)
                                                                        else [claims.get("aud")]),
             f"roles={sorted(roles)} site={claims.get('site') if claims else None}")
    tr.check("tokens never carry the AD group roles (GG-YAW-*)",
             claims is not None and not any(r.startswith("GG-YAW-") for r in roles), sorted(roles))
    tr.check(f"staff_token_has_no_privacy_consent_claim ({no_consent}/{len(rows)})", no_consent == len(rows))


def deletion_checks(token):
    """YAW-41: no AD account may be deleted. Keycloak offers it no deletion, and ms-donors sees what makes it refuse:
    the federation link and the staff role, read with its service account."""
    rows = staff()
    clean = offered = seen = 0
    service = tr.service_token()
    for user, (role, _site) in rows.items():
        local = local_user(token, user)
        account = tr.admin("/clients?clientId=account", token)[2][0]["id"]
        realm_roles, account_roles = (
            {r["name"] for r in tr.admin(f"/users/{local['id']}/role-mappings/{path}/composite", token)[2]}
            for path in ("realm", f"clients/{account}"))
        clean += "delete-account" not in account_roles and "donor" not in realm_roles
        offered += tr.offered_self_deletion(user, password(user))
        if service:
            link = tr.admin(f"/users/{local['id']}", service)[2].get("federationLink")
            roles = tr.admin(f"/users/{local['id']}/role-mappings/realm/composite", service)[2]
            seen += bool(link) and role in {r["name"] for r in roles}
    tr.check(f"AD accounts have neither delete-account nor donor ({clean}/{len(rows)})", clean == len(rows))
    tr.check(f"hu05_ad_account_cannot_delete_itself ({len(rows) - offered}/{len(rows)})",
             offered == 0 and all(local_user(token, user) for user in rows))
    tr.check(f"ms-donors sees federation link and staff role of the AD accounts ({seen}/{len(rows)})",
             seen == len(rows))


def mapperless_check(token, uid):
    """Without its mappers (AD switched off here; the same when AD cannot be reached) an AD account stays out of reach."""
    provider = next(c for c in tr.admin("/components?type=org.keycloak.storage.UserStorageProvider", token)[2]
                    if c["name"] == PROVIDER)

    def enable(value):
        config = {**provider["config"], "enabled": [value], "bindCredential": ["**********"]}
        tr.admin(f"/components/{provider['id']}", token, "PUT", {**provider, "config": config})
        tr.admin("/clear-user-cache", token, "POST")

    enabled = provider["config"]["enabled"][0]
    try:
        enable("false")
        member = tr.member(token, uid, wait=False)
        service = tr.service_token()
        link = {"identityProvider": "google", "userId": tr.secrets.token_hex(8), "userName": "x"}
        statuses = [tr.admin(f"/users/{uid}/federated-identity/google", service, "POST", link)[0]]
        if statuses == [403]:
            statuses.append(tr.admin(f"/users/{uid}", service, "DELETE")[0])
        else:
            tr.admin(f"/users/{uid}/federated-identity/google", token, "DELETE")
    finally:
        enable(enabled)
    tr.check("an AD account without its mappers is outside the group and still refused (link, delete)",
             not member and statuses == [403, 403], f"member={member} {statuses}")


def protection_checks(token):
    """YAW-41: the ms-donors secret reaches no AD account. Only reads, safe on qa."""
    rows = staff()
    members = donors = manageable = 0
    service = tr.service_token()
    for user in rows:
        uid = local_user(token, user)["id"]
        members += tr.member(token, uid)
        donors += tr.member(token, uid, "yawar-donors", wait=False)
        # `access` is Keycloak's own answer to what the caller may do with the account.
        manageable += tr.admin(f"/users/{uid}", service)[2].get("access", {}).get("manage") is not False
    tr.check(f"AD accounts are members of {tr.PROTECTED_GROUP} ({members}/{len(rows)})", members == len(rows))
    tr.check(f"no AD account is a member of yawar-donors ({donors}/{len(rows)})", donors == 0)
    tr.check(f"Keycloak says ms-donors may manage no AD account ({manageable}/{len(rows)})", manageable == 0)


def intrusive_checks(token):
    """The attempts themselves, new AD users and AD switched off: any of them damages accounts if the protection fails,
    or disturbs the staff. Local stack only (make ad-federation-check), never on qa."""
    rows = staff()
    untouched = 0
    service = tr.service_token()
    for user in rows:
        through, unchanged = tr.refused(token, service, local_user(token, user)["id"])
        untouched += not through and unchanged
        if through or not unchanged:
            print(f"      {user}: not refused {through}, unchanged={unchanged}")
    tr.check(f"ms-donors can do nothing to an AD account ({untouched}/{len(rows)})", untouched == len(rows))
    mapperless_check(token, local_user(token, "yw.admin01")["id"])

    # Operations on every imported account at once. The harmless sync goes first: the others only if it is refused.
    provider = next(c["id"] for c in tr.admin("/components?type=org.keycloak.storage.UserStorageProvider", token)[2]
                    if c["name"] == PROVIDER)
    statuses = [tr.admin(f"/user-storage/{provider}/sync?action=triggerChangedUsersSync", service, "POST")[0]]
    if statuses == [403]:
        statuses += [tr.admin(f"/user-storage/{provider}/{action}", service, "POST")[0]
                     for action in ("unlink-users", "remove-imported-users")]
    linked = sum(bool(tr.admin(f"/users/{local_user(token, user)['id']}", token)[2].get("federationLink"))
                 for user in rows)
    tr.check(f"ms-donors cannot sync, unlink or remove the AD accounts at once ({linked}/{len(rows)} still linked)",
             statuses == [403, 403, 403] and linked == len(rows), statuses)

    # Accounts new in AD, without any sync: one imported by its first sign-in, one by a search of ms-donors itself.
    for user, group, how in (("yw.guard01", None, "its first sign-in"),
                             ("yw.guard02", "GG-YAW-ADMINISTRATOR", "a search of ms-donors")):
        pw = f"Yw-{tr.secrets.token_hex(8)}-7a"
        uid = None
        samba("user", "delete", user)
        try:
            created = samba("user", "create", user, pw, "--userou=OU=Personal,OU=Yawar", "--given-name=Guard",
                            f"--surname={user[3:]}", f"--mail-address={user}@yawar.lab")
            created = created and (not group or samba("group", "addmembers", group, user))
            if group:
                found = tr.admin(f"/users?username={user}&exact=true", tr.service_token())[2]
                uid = found[0]["id"] if found else None
            else:
                claims = sign_in(user, pw)[0]
                uid = claims["sub"] if claims else None
            through, unchanged = tr.refused(token, tr.service_token(), uid) if uid else ({"no account": 0}, False)
            claims, err = sign_in(user, pw)
            tr.check(f"an AD account imported by {how} is protected, and signs in with a token without groups",
                     created and not through and unchanged and claims is not None and "groups" not in claims,
                     f"created={created} not refused {through} unchanged={unchanged} {err}")
        finally:
            if uid:
                tr.admin(f"/users/{uid}", token, "DELETE")
            samba("user", "delete", user)


def disabled_check():
    pw = password(DISABLE_USER)
    before = during = after = None
    disabled = reenabled = False
    err_after = ""
    try:
        samba("user", "enable", DISABLE_USER)
        before, _ = sign_in(DISABLE_USER, pw)
        disabled = samba("user", "disable", DISABLE_USER)
        during = sign_in(DISABLE_USER, pw)[0] if disabled else object()
    finally:
        reenabled = samba("user", "enable", DISABLE_USER)
        if not reenabled:
            print(f"\n!!! WARNING: could not re-enable {DISABLE_USER} in AD. Run manually:\n"
                  f"!!!   docker compose --env-file deploy/local/.env -f deploy/local/docker-compose.yml "
                  f"exec samba-ad samba-tool user enable {DISABLE_USER}\n")
    after, err_after = sign_in(DISABLE_USER, pw)
    tr.check("disabled AD account cannot sign in, and can again once re-enabled",
             before is not None and disabled and during is None and reenabled and after is not None,
             f"before={before is not None} disabled={disabled} during={'blocked' if during is None else 'LOGGED IN'} "
             f"reenabled={reenabled} after={after is not None} {err_after}")


def read_only_check(token):
    user = local_user(token, "yw.recruit01")
    uid = user["id"]
    status, _, _ = tr.admin(f"/users/{uid}/reset-password", token, "PUT",
                            {"type": "password", "value": "Cambio-" + tr.secrets.token_hex(6), "temporary": False})
    tr.check("password cannot be changed in Keycloak (READ_ONLY)", status >= 400, status)
    claims, _ = sign_in("yw.recruit01", password("yw.recruit01"))
    tr.check("the AD password still works after the rejected change", claims is not None)
    status, _, _ = tr.admin(f"/users/{uid}", token, "PUT", {**user, "lastName": "Changed"})
    tr.check("profile data cannot be written back to AD", status >= 400, status)
    _, _, after = tr.admin(f"/users/{uid}", token)
    tr.check("last name still comes from AD", after.get("lastName") == "One", after.get("lastName"))


def run_checks(intrusive):
    print(f"Keycloak {tr.KC} realm {tr.REALM}: AD federation")
    token = tr.admin_token()
    ad = provider_checks(token)
    if ad:
        sync_check(token, ad)
        role_checks(token)
        deletion_checks(tr.admin_token())
        protection_checks(tr.admin_token())
        if intrusive:
            intrusive_checks(tr.admin_token())
        else:
            print("SKIP  attempts on AD accounts, new AD users and AD switched off (local only: --intrusive)")
        disabled_check()
        read_only_check(tr.admin_token())
    failed = [n for n, ok in tr.results if not ok]
    print(f"\n{len(tr.results) - len(failed)} passed, {len(failed)} failed")
    return 1 if failed else 0


def show_token(user):
    if user not in staff():
        sys.exit(f"unknown user {user!r}; users: " + ", ".join(staff()))
    claims, err = sign_in(user, password(user))
    if claims is None:
        sys.exit(f"sign-in failed for {user}: {err}")
    shown = {k: claims.get(k) for k in ("iss", "azp", "aud", "sub", "preferred_username", "email", "site", "idp")}
    shown["realm_roles"] = claims["realm_access"]["roles"]
    shown["expires_in_s"] = claims["exp"] - claims["iat"]
    print(json.dumps({k: v for k, v in shown.items() if v is not None}, indent=2))


if __name__ == "__main__":
    if sys.argv[1:] in (["check"], ["check", "--intrusive"]):
        sys.exit(run_checks("--intrusive" in sys.argv))
    if len(sys.argv) == 3 and sys.argv[1] == "token":
        show_token(sys.argv[2])
    else:
        sys.exit(__doc__)
