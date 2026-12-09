#!/usr/bin/env python3
"""Integration and functional checks of the Keycloak realm as code (YAW-31), against a running Keycloak.

Usage:  python3 -I deploy/keycloak/test_realm.py            (make keycloak-check)
Account deletion (HU-05) is checked with the ms-donors service account: DONORS_KEYCLOAK_CLIENT_SECRET.
The same account then attacks staff accounts, the protection of ADR-047.
HU-02 (Google) is tested against a mock OIDC provider: start it with `make up PROFILE=idp-mock`; without it
those checks are skipped. The test IdP `google-test` is created through the admin API and deleted afterwards.
Env:    KC_URL (http://localhost:8080), KC_REALM (yawar-dev), KC_WEB_URL (http://localhost:5173),
        KEYCLOAK_ADMIN_USER / KEYCLOAK_ADMIN_PASSWORD (master admin), MAILPIT_URL (http://localhost:8025)
Only fictional test users are created (…@example.test) and they are deleted at the end.
Exit code 0 when every check passes.
"""
import base64
import hashlib
import html
import http.cookiejar
import json
import os
import re
import secrets
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

KC = os.environ.get("KC_URL", "http://localhost:8080").rstrip("/")
REALM = os.environ.get("KC_REALM", "yawar-dev")
WEB = os.environ.get("KC_WEB_URL", "http://localhost:5173").rstrip("/")
MAILPIT = os.environ.get("MAILPIT_URL", "http://localhost:8025").rstrip("/")
# OIDC stub standing in for Google (compose profile idp-mock): reached by the browser at IDP_MOCK_URL and by
# Keycloak (inside the compose network) at IDP_MOCK_INTERNAL.
IDP_MOCK = os.environ.get("IDP_MOCK_URL", "http://localhost:" + os.environ.get("IDP_MOCK_PORT", "8099")).rstrip("/")
IDP_MOCK_INTERNAL = os.environ.get("IDP_MOCK_INTERNAL_URL", "http://idp-mock:8080").rstrip("/")
TEST_IDP = "google-test"
ADMIN_USER = os.environ["KEYCLOAK_ADMIN_USER"]
ADMIN_PASSWORD = os.environ["KEYCLOAK_ADMIN_PASSWORD"]
CLIENT = "yawar-web"
REDIRECT = WEB + "/callback"
# Apps that serve the web build themselves, always on the same origin in every realm.
APP_CLIENTS = {"yawar-desktop": "http://localhost:5180", "yawar-mobile": "http://localhost"}
ROLES = ["donor", "recruitment", "logistics", "hospital", "administrator", "auditor", "agent"]

CONSENT_REQUIRED = "Necesitamos tu consentimiento para tratar tus datos (LOPDP) y crear tu cuenta."
DUPLICATE_EMAIL = "Este correo ya está registrado. Inicia sesión o recupera tu contraseña."

results = []


def check(name, condition, detail=""):
    results.append((name, bool(condition)))
    print(("PASS  " if condition else "FAIL  ") + name + (f"  ({detail})" if detail and not condition else ""))


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def request(url, data=None, headers=None, method=None, opener=None):
    body = None
    if data is not None:
        body = data if isinstance(data, bytes) else urllib.parse.urlencode(data, doseq=True).encode()
    req = urllib.request.Request(url, data=body, headers=headers or {}, method=method)
    try:
        with (opener or urllib.request.build_opener()).open(req, timeout=15) as res:
            return res.status, dict(res.headers), res.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, dict(e.headers), e.read().decode()


def admin_token():
    status, _, body = request(f"{KC}/realms/master/protocol/openid-connect/token", {
        "grant_type": "password", "client_id": "admin-cli", "username": ADMIN_USER, "password": ADMIN_PASSWORD})
    assert status == 200, f"admin login failed: {status}"
    return json.loads(body)["access_token"]


def admin(path, token, method="GET", payload=None):
    headers = {"Authorization": f"Bearer {token}", "Accept": "application/json"}
    data = None
    if payload is not None:
        headers["Content-Type"] = "application/json"
        data = json.dumps(payload).encode()
    status, res_headers, body = request(f"{KC}/admin/realms/{REALM}{path}", data, headers, method)
    return status, res_headers, (json.loads(body) if body.strip().startswith(("{", "[")) else body)


def jwt_claims(token):
    part = token.split(".")[1]
    return json.loads(base64.urlsafe_b64decode(part + "=" * (-len(part) % 4)))


class LocalhostCookiePolicy(http.cookiejar.DefaultCookiePolicy):
    """Keycloak marks its cookies Secure; browsers still send them to http://localhost, so do the same there only."""

    def return_ok_secure(self, cookie, request):
        host = urllib.parse.urlparse(request.get_full_url()).hostname
        return host in ("localhost", "127.0.0.1") or super().return_ok_secure(cookie, request)


def browser():
    jar = http.cookiejar.CookieJar(policy=LocalhostCookiePolicy())
    follow = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))
    no_follow = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar), NoRedirect)
    return follow, no_follow


def pkce_pair():
    verifier = base64.urlsafe_b64encode(secrets.token_bytes(32)).rstrip(b"=").decode()
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
    return verifier, challenge


def auth_url(challenge=None):
    params = {"client_id": CLIENT, "response_type": "code", "redirect_uri": REDIRECT, "scope": "openid",
              "state": secrets.token_hex(8), "ui_locales": "es"}
    if challenge:
        params.update(code_challenge=challenge, code_challenge_method="S256")
    return f"{KC}/realms/{REALM}/protocol/openid-connect/auth?" + urllib.parse.urlencode(params)


def form_action(page):
    m = re.search(r'<form[^>]+action="([^"]+)"', page)
    return html.unescape(m.group(1)) if m else None


# --------------------------------------------------------------------------------------------------------
def configuration_checks(token):
    status, _, realm = admin("", token)
    check("realm exists", status == 200, status)
    check("self-registration enabled, email as username", realm.get("registrationAllowed")
          and realm.get("registrationEmailAsUsername"))
    check("email verification and password reset enabled", realm.get("verifyEmail") and realm.get("resetPasswordAllowed"))
    check("brute-force protection on", realm.get("bruteForceProtected"))
    check("password policy min length 10", "length(10)" in (realm.get("passwordPolicy") or ""))
    check("Spanish default locale", realm.get("defaultLocale") == "es")
    check("access token lifespan 5 min", realm.get("accessTokenLifespan") == 300)
    check("SMTP configured", bool((realm.get("smtpServer") or {}).get("host")))

    _, _, roles = admin("/roles", token)
    names = {r["name"] for r in roles}
    check("realm roles " + ", ".join(ROLES), set(ROLES) <= names, sorted(names))
    _, _, composites = admin(f"/roles/default-roles-{REALM}/composites/realm", token)
    check("new users get the donor role", "donor" in {r["name"] for r in composites})
    check("new users get no staff role", not ({r["name"] for r in composites} & (set(ROLES) - {"donor"})))
    account = admin("/clients?clientId=account", token)[2][0]["id"]
    _, _, composites = admin(f"/roles/default-roles-{REALM}/composites/clients/{account}", token)
    check("new users cannot delete their account in Keycloak (YAW-41)",
          "delete-account" not in {r["name"] for r in composites})
    _, _, action = admin("/authentication/required-actions/delete_account", token)
    check("delete_account action disabled", action.get("enabled") is False, action)

    _, _, clients = admin(f"/clients?clientId={CLIENT}", token)
    c = clients[0] if clients else {}
    check("yawar-web is a public client", c.get("publicClient") is True)
    check("only Authorization Code flow (no implicit, no password grant)", c.get("standardFlowEnabled")
          and not c.get("implicitFlowEnabled") and not c.get("directAccessGrantsEnabled"))
    check("PKCE S256 required", (c.get("attributes") or {}).get("pkce.code.challenge.method") == "S256")
    check("only exact redirect URIs (callback, silent SSO)", sorted(c.get("redirectUris") or [])
          == sorted([WEB + "/callback", WEB + "/silent-check-sso.html"]), c.get("redirectUris"))
    check("no offline tokens for the browser client", "offline_access" not in (c.get("optionalClientScopes") or [])
          and "offline_access" not in (c.get("defaultClientScopes") or []))

    for client_id, origin in APP_CLIENTS.items():
        app_client_checks(token, c, client_id, origin)

    status, _, idp = admin("/identity-provider/instances/google", token)
    check("Google identity provider defined", status == 200 and idp.get("providerId") == "google")
    check("Google client secret not exposed by the admin API",
          (idp.get("config") or {}).get("clientSecret") in ("**********", None, "not-configured"))

    _, _, profile = admin("/users/profile", token)
    consent = next((a for a in profile.get("attributes", []) if a["name"] == "privacy_consent"), None)
    check("privacy_consent attribute required for users", consent is not None
          and "user" in ((consent.get("required") or {}).get("roles") or []))


def mapper_settings(client):
    # Keycloak adds introspection.token.claim on its own to some mappers; the realm files do not set it.
    return sorted((m["name"], m["protocolMapper"],
                   sorted((k, v) for k, v in m["config"].items() if k != "introspection.token.claim"))
                  for m in client.get("protocolMappers") or [])


def scope_mapped_roles(token, client):
    _, _, roles = admin(f"/clients/{client.get('id')}/scope-mappings/realm", token)
    return sorted(r["name"] for r in roles) if isinstance(roles, list) else None


def app_client_checks(token, web, client_id, origin):
    """The desktop (YAW-220) and Android (YAW-221) clients are yawar-web on the fixed origin of each app."""
    _, _, clients = admin(f"/clients?clientId={client_id}", token)
    c = clients[0] if clients else {}
    check(f"{client_id} is a public client", c.get("publicClient") is True)
    check(f"{client_id}: only Authorization Code flow", c.get("standardFlowEnabled")
          and not c.get("implicitFlowEnabled") and not c.get("directAccessGrantsEnabled"))
    check(f"{client_id}: PKCE S256 required", (c.get("attributes") or {}).get("pkce.code.challenge.method") == "S256")
    check(f"{client_id}: only its callback and silent SSO redirect URIs", sorted(c.get("redirectUris") or [])
          == sorted([origin + "/callback", origin + "/silent-check-sso.html"]), c.get("redirectUris"))
    check(f"{client_id}: only its own web origin", c.get("webOrigins") == [origin], c.get("webOrigins"))
    check(f"{client_id}: same default and optional scopes as yawar-web",
          sorted(c.get("defaultClientScopes") or []) == sorted(web.get("defaultClientScopes") or [])
          and sorted(c.get("optionalClientScopes") or []) == sorted(web.get("optionalClientScopes") or []))
    check(f"{client_id}: same token mappers as yawar-web", bool(c) and mapper_settings(c) == mapper_settings(web))
    check(f"{client_id}: same role scope mappings as yawar-web", bool(c) and c.get("fullScopeAllowed") is False
          and scope_mapped_roles(token, c) == scope_mapped_roles(token, web))

    _, challenge = pkce_pair()
    url = auth_url(challenge).replace("client_id=" + CLIENT, "client_id=" + client_id).replace(
        urllib.parse.quote(REDIRECT, safe=""), urllib.parse.quote(origin + "/callback", safe=""))
    status, _, page = request(url)
    check(f"{client_id}: authorization request shows the login page", status == 200 and form_action(page), status)


def pkce_login_checks(token):
    email = f"pkce-{secrets.token_hex(4)}@example.test"
    password = "Prueba-" + secrets.token_hex(6)
    status, headers, _ = admin("/users", token, "POST", {
        "username": email, "email": email, "firstName": "Ana", "lastName": "Prueba", "enabled": True,
        "emailVerified": True, "attributes": {"privacy_consent": ["accepted"]},
        "credentials": [{"type": "password", "value": password, "temporary": False}]})
    check("admin can create a fictional donor", status == 201, status)
    user_id = headers.get("Location", "").rsplit("/", 1)[-1]
    try:
        follow, no_follow = browser()
        status, headers, _ = request(auth_url(), opener=no_follow)
        loc = headers.get("Location", "")
        check("authorization request without PKCE is rejected", status == 302 and "error=" in loc
              and "code=" not in loc, loc[:100])

        verifier, challenge = pkce_pair()
        _, _, page = request(auth_url(challenge), opener=follow)
        check("login page served in Spanish", 'lang="es"' in page)
        status, headers, _ = request(form_action(page), {"username": email, "password": password}, opener=no_follow)
        location = headers.get("Location", "")
        code = urllib.parse.parse_qs(urllib.parse.urlparse(location).query).get("code", [None])[0]
        check("login redirects back to the web app with a code", status == 302 and location.startswith(REDIRECT)
              and code, location[:80])

        status, _, body = request(f"{KC}/realms/{REALM}/protocol/openid-connect/token", {
            "grant_type": "authorization_code", "client_id": CLIENT, "code": code, "redirect_uri": REDIRECT})
        check("code without code_verifier is rejected", status == 400, status)

        # Second authorization with the existing session: Keycloak answers straight away with a new code.
        verifier, challenge = pkce_pair()
        status, headers, _ = request(auth_url(challenge), opener=no_follow)
        code = urllib.parse.parse_qs(urllib.parse.urlparse(headers.get("Location", "")).query).get("code", [None])[0]
        status, _, body = request(f"{KC}/realms/{REALM}/protocol/openid-connect/token", {
            "grant_type": "authorization_code", "client_id": CLIENT, "code": code, "redirect_uri": REDIRECT,
            "code_verifier": verifier})
        check("code + code_verifier returns tokens", status == 200, body[:120])
        claims = jwt_claims(json.loads(body)["access_token"]) if status == 200 else {}
        check("access token carries the donor role", "donor" in (claims.get("realm_access") or {}).get("roles", []))
        aud = claims.get("aud")
        check("access token audience includes yawar-api", "yawar-api" in (aud if isinstance(aud, list) else [aud]))
        check("access token issuer is the realm", claims.get("iss") == f"{KC}/realms/{REALM}", claims.get("iss"))
        check("access token has sub and verified email", bool(claims.get("sub")) and claims.get("email") == email
              and claims.get("email_verified") is True)
        check("access token carries the privacy consent", claims.get("privacy_consent") == ["accepted"],
              claims.get("privacy_consent"))
        roles = set((claims.get("realm_access") or {}).get("roles", []))
        check("donor token has no staff, agent or offline roles",
              not roles & {"recruitment", "logistics", "hospital", "administrator", "auditor", "agent", "offline_access"},
              sorted(roles))

        # ms-donors refuses deleted accounts by auth_time: it is the time of the sign-in, not of the token.
        time.sleep(1.5)
        status, _, refreshed = request(f"{KC}/realms/{REALM}/protocol/openid-connect/token", {
            "grant_type": "refresh_token", "client_id": CLIENT,
            "refresh_token": json.loads(body).get("refresh_token")})
        later = jwt_claims(json.loads(refreshed)["access_token"]) if status == 200 else {}
        check("access token has a numeric auth_time that a refresh keeps",
              type(claims.get("auth_time")) is int and later.get("auth_time") == claims["auth_time"]
              and later.get("iat", 0) > claims.get("iat", 0),
              f"status={status} auth_time={claims.get('auth_time')!r} after={later.get('auth_time')!r}")
        print(f"      auth_time={claims.get('auth_time')!r} iat={claims.get('iat')} -> after refresh "
              f"auth_time={later.get('auth_time')!r} iat={later.get('iat')}")

        status, headers, _ = request(auth_url(challenge).replace(urllib.parse.quote(REDIRECT, safe=""),
                                     urllib.parse.quote(WEB + "/evil", safe="")), opener=no_follow)
        check("unregistered redirect_uri is refused", status == 400 or "evil" not in headers.get("Location", ""))

        status, _, _ = request(f"{KC}/realms/{REALM}/protocol/openid-connect/token", {
            "grant_type": "password", "client_id": CLIENT, "username": email, "password": password})
        check("password grant is disabled for yawar-web", status in (400, 401), status)
    finally:
        if user_id:
            admin(f"/users/{user_id}", token, "DELETE")


def registration_checks(token):
    email = f"signup-{secrets.token_hex(4)}@example.test"
    try:
        _registration_checks(token, email)
    finally:
        _, _, users = admin(f"/users?email={urllib.parse.quote(email)}&exact=true", token)
        for u in users if isinstance(users, list) else []:
            admin(f"/users/{u['id']}", token, "DELETE")
        request(f"{MAILPIT}/api/v1/search?query=" + urllib.parse.quote(f"to:{email}"), method="DELETE")


def _registration_checks(token, email):
    password = "Prueba-" + secrets.token_hex(6)
    follow, _ = browser()
    _, challenge = pkce_pair()
    _, _, login = request(auth_url(challenge), opener=follow)
    m = re.search(r'href="([^"]*login-actions/registration[^"]*)"', login)
    check("login page links to self-registration", m is not None)
    if not m:
        return
    _, _, form = request(urllib.parse.urljoin(KC, html.unescape(m.group(1))), opener=follow)
    check("registration form asks for the privacy consent", "privacy_consent" in form)

    action = form_action(form)
    check("registration form has an action", action is not None)
    if not action:
        return
    # Names are optional (data minimization): HU-01 asks for email, password and consent only.
    fields = {"email": email, "password": password, "password-confirm": password}
    _, _, page = request(action, fields, opener=follow)
    check("registration without consent is refused", "privacy_consent" in page and "verify" not in page.lower()
          and "verific" not in page.lower(), page[:120])
    _, _, none = admin(f"/users?email={urllib.parse.quote(email)}&exact=true", token)
    check("hu01_sc3_without_consent_no_account_and_reason",
          not none and CONSENT_REQUIRED in html.unescape(page), " ".join(re.findall(r"(?:Necesit|Este correo|obligatorio|Please|exist|registrad)[^<]{0,120}", html.unescape(page))))

    action = form_action(page)
    if not action:
        check("registration form shown again after the refusal", False)
        return
    _, _, page = request(action, dict(fields, privacy_consent="accepted"), opener=follow)
    check("registration with consent succeeds and asks to verify the email",
          "verif" in page.lower(), page[:160])

    found = False
    for _ in range(10):
        _, _, body = request(f"{MAILPIT}/api/v1/search?query=" + urllib.parse.quote(f"to:{email}"))
        if body and json.loads(body).get("messages_count", 0) > 0:
            found = True
            break
        time.sleep(1)
    check("verification email delivered to Mailpit", found)

    _, _, users = admin(f"/users?email={urllib.parse.quote(email)}&exact=true", token)
    if users:
        u = users[0]
        check("registered user stored the consent", (u.get("attributes") or {}).get("privacy_consent") == ["accepted"])
        _, _, roles = admin(f"/users/{u['id']}/role-mappings/realm/composite", token)
        check("registered user is a donor", "donor" in {r["name"] for r in roles})
        check("hu01_sc1_account_created_with_donor_role_and_verification_email",
              "donor" in {r["name"] for r in roles} and found and not u.get("emailVerified"))

        # Scenario 2: the same email again (another browser session) suggests sign-in or password recovery.
        again, _ = browser()
        _, _, login = request(auth_url(pkce_pair()[1]), opener=again)
        m = re.search(r'href="([^"]*login-actions/registration[^"]*)"', login)
        _, _, form = request(urllib.parse.urljoin(KC, html.unescape(m.group(1))), opener=again)
        _, _, page = request(form_action(form), {"email": email, "password": password, "password-confirm": password,
                                                  "privacy_consent": "accepted"}, opener=again)
        _, _, same = admin(f"/users?email={urllib.parse.quote(email)}&exact=true", token)
        check("hu01_sc2_duplicate_email_suggests_signin_or_recovery",
              DUPLICATE_EMAIL in html.unescape(page) and len(same) == 1, " ".join(re.findall(r"(?:Necesit|Este correo|obligatorio|Please|exist|registrad)[^<]{0,120}", html.unescape(page))))
        member(token, u["id"], "yawar-donors")
        status = admin(f"/users/{u['id']}", service_token(), "DELETE")[0]
        check("ms-donors deletes an account that just signed up with a password", status == 204, status)


# --- HU-35: recover my password ---------------------------------------------------------------------------
def mails_to(email):
    _, _, body = request(f"{MAILPIT}/api/v1/search?query=" + urllib.parse.quote(f"to:{email}"))
    return json.loads(body).get("messages") or []


def request_reset(email):
    """"Forgot password" from the login page. Returns the browser and the page Keycloak answers with."""
    _, no_follow = browser()
    url, login, _ = walk(no_follow, auth_url(pkce_pair()[1]))
    m = re.search(r'href="([^"]*login-actions/reset-credentials[^"]*)"', login or "")
    if not m:
        return no_follow, None
    url, form, _ = walk(no_follow, urllib.parse.urljoin(url, html.unescape(m.group(1))))
    _, page, _ = walk(no_follow, urllib.parse.urljoin(url, form_action(form)), {"username": email})
    return no_follow, page


def password_login(email, password):
    _, no_follow = browser()
    url, page, _ = walk(no_follow, auth_url(pkce_pair()[1]))
    return bool(walk(no_follow, urllib.parse.urljoin(url, form_action(page)),
                     {"username": email, "password": password})[2])


def password_reset_checks(token):
    email = f"reset-{secrets.token_hex(4)}@example.test"
    unknown = f"nobody-{secrets.token_hex(4)}@example.test"
    old, new = ("Prueba-" + secrets.token_hex(6) for _ in range(2))
    status, headers, _ = admin("/users", token, "POST", {
        "username": email, "email": email, "enabled": True, "emailVerified": True,
        "attributes": {"privacy_consent": ["accepted"]},
        "credentials": [{"type": "password", "value": old, "temporary": False}]})
    check("pre-created account for the password reset", status == 201, status)
    user_id = headers.get("Location", "").rsplit("/", 1)[-1]
    try:
        _password_reset_checks(email, unknown, old, new)
    finally:
        if user_id:
            admin(f"/users/{user_id}", token, "DELETE")
        request(f"{MAILPIT}/api/v1/search?query=" + urllib.parse.quote(f"to:{email}"), method="DELETE")


def _password_reset_checks(email, unknown, old, new):
    _, unknown_page = request_reset(unknown)
    browser_of_user, page = request_reset(email)
    check("login page links to forgot password", page is not None)
    if page is None:
        return

    def notice(p):
        m = re.search(r'class="[^"]*kc-feedback-text[^"]*"[^>]*>([^<]+)<', p or "")
        return m.group(1).strip() if m else None

    messages = []
    for _ in range(10):
        messages = mails_to(email)
        if messages:
            break
        time.sleep(1)
    check("password reset does not reveal whether the email exists",
          notice(page) and notice(page) == notice(unknown_page) and not mails_to(unknown),
          f"{notice(page)!r} / {notice(unknown_page)!r}")
    text = ""
    if messages:
        _, _, body = request(f"{MAILPIT}/api/v1/message/{messages[0]['ID']}")
        text = json.loads(body).get("Text", "")
    m = re.search(r"https?://\S+login-actions/action-token\?\S+", text)
    check("password reset email delivered to Mailpit with its link", m is not None, text[:120])
    if not m:
        return
    link = m.group(0).rstrip(">)")
    claims = jwt_claims(urllib.parse.parse_qs(urllib.parse.urlparse(link).query)["key"][0])
    lifespan = claims.get("exp", 0) - claims.get("iat", 0)
    # iat and exp are taken one after the other, so a second boundary may fall between them.
    check("hu35_sc1_reset_link_expires_in_30_minutes", claims.get("typ") == "reset-credentials"
          and 1799 <= lifespan <= 1801 and "30 minutos" in text, f"{claims.get('typ')} {lifespan}s")

    url, page, _ = walk(browser_of_user, link)
    asks_new_password = 'name="password-new"' in (page or "")
    code = None
    if asks_new_password:
        _, _, code = walk(browser_of_user, urllib.parse.urljoin(url, form_action(page)),
                          {"password-new": new, "password-confirm": new})
    check("hu35_sc1_reset_link_sets_a_new_password", asks_new_password and bool(code)
          and password_login(email, new) and not password_login(email, old))

    for who, opener in (("the same browser", browser_of_user), ("another browser", browser()[1])):
        _, page, code = walk(opener, link)
        # With a session, a used link may land in the app, but never on the new password form again.
        check(f"hu35_sc1_reset_link_is_single_use_in_{who.replace(' ', '_')}",
              'name="password-new"' not in (page or "") and (opener is browser_of_user or not code))


# --- HU-02: sign up with Google (the realm's first broker login flow, tested with an OIDC stub) -------------
def mock_available():
    try:
        status, _, _ = request(f"{IDP_MOCK}/default/.well-known/openid-configuration")
        return status == 200
    except OSError:
        return False


def create_test_idp(token):
    """OIDC IdP like `google` (same flow, trustEmail) but pointing to the stub. Removed by the caller."""
    admin(f"/identity-provider/instances/{TEST_IDP}", token, "DELETE")
    status, _, body = admin("/identity-provider/instances", token, "POST", {
        "alias": TEST_IDP, "providerId": "oidc", "enabled": True, "trustEmail": True, "storeToken": False,
        "firstBrokerLoginFlowAlias": "yawar-first-broker-login",
        "config": {"clientId": "yawar", "clientSecret": secrets.token_hex(8), "clientAuthMethod": "client_secret_post",
                   "authorizationUrl": f"{IDP_MOCK}/default/authorize", "tokenUrl": f"{IDP_MOCK_INTERNAL}/default/token",
                   "jwksUrl": f"{IDP_MOCK_INTERNAL}/default/jwks", "issuer": f"{IDP_MOCK_INTERNAL}/default",
                   "validateSignature": "true", "useJwksUrl": "true", "disableUserInfo": "true",
                   "defaultScope": "openid email profile", "syncMode": "IMPORT", "pkceEnabled": "false"}})
    return status == 201


def walk(opener, url, data=None):
    """Follow redirects by hand until the web app callback (returned as `code`) or an HTML page."""
    for _ in range(15):
        status, headers, body = request(url, data, opener=opener)
        data = None
        loc = headers.get("Location") or headers.get("location")
        if status in (301, 302, 303) and loc:
            url = urllib.parse.urljoin(url, loc)
            if url.startswith(REDIRECT):
                return url, None, urllib.parse.parse_qs(urllib.parse.urlparse(url).query).get("code", [None])[0]
            continue
        return url, body, None
    return url, "", None


def form_values(page):
    """Prefilled text inputs of the first form of a Keycloak page (what a browser would submit)."""
    values = {}
    for tag in re.findall(r"<input[^>]*>", page or ""):
        name = re.search(r'name="([^"]+)"', tag)
        kind = re.search(r'type="([^"]+)"', tag)
        value = re.search(r'value="([^"]*)"', tag)
        if name and (kind.group(1) if kind else "text") in ("text", "email") and name.group(1) != "cancel":
            values[name.group(1)] = html.unescape(value.group(1)) if value else ""
    return values


def google_login(claims, subject, pending=None):
    """Browser-less login with the stub IdP. Returns (browser, page url, html, code) of where the flow stopped."""
    follow, no_follow = browser()
    verifier, challenge = pkce_pair()
    url, page, code = walk(no_follow, auth_url(challenge) + "&kc_idp_hint=" + TEST_IDP)
    if page is not None and "claims" in page:  # stub login form: the typed claims become the id token
        url, page, code = walk(no_follow, url, {"username": subject, "claims": json.dumps(claims)})
    return no_follow, url, page, code, verifier


def token_for(code, verifier):
    status, _, body = request(f"{KC}/realms/{REALM}/protocol/openid-connect/token", {
        "grant_type": "authorization_code", "client_id": CLIENT, "code": code, "redirect_uri": REDIRECT,
        "code_verifier": verifier})
    return jwt_claims(json.loads(body)["access_token"]) if status == 200 else {}


def users_by_email(token, email):
    _, _, users = admin(f"/users?email={urllib.parse.quote(email)}&exact=true", token)
    return users if isinstance(users, list) else []


def google_checks(token):
    if not mock_available():
        print(f"SKIP  HU-02 Google checks: OIDC stub not running at {IDP_MOCK} (make up PROFILE=idp-mock)")
        return
    # Local dev only: the test IdP is created in the realm and always deleted in `finally`.
    emails = [f"google-{secrets.token_hex(4)}@example.test" for _ in range(3)]
    try:
        ok = create_test_idp(token)
        check("test OIDC identity provider google-test created", ok)
        if ok:
            _google_checks(token, *emails)
    finally:
        admin(f"/identity-provider/instances/{TEST_IDP}", token, "DELETE")
        for e in emails:
            for u in users_by_email(token, e):
                admin(f"/users/{u['id']}", token, "DELETE")


def _google_checks(token, new_email, verified_email, unverified_email):
    # Scenario 1: a new Google user is created from the Google claims; only the privacy consent is asked.
    claims = {"email": new_email, "email_verified": True, "given_name": "Gabriela", "family_name": "Quishpe"}
    nf, url, page, code, verifier = google_login(claims, "sub-" + secrets.token_hex(4))
    fields = form_values(page)
    # "Review profile" shows the profile prefilled from Google; the only thing the user has to do is tick the consent.
    check("hu02_sc1_review_profile_prefilled_from_google_and_asks_only_the_consent",
          fields.get("email") == new_email and fields.get("firstName") == "Gabriela"
          and fields.get("lastName") == "Quishpe" and "privacy_consent" in (page or "")
          and set(fields) <= {"email", "firstName", "lastName", "username"}, fields)
    if page is not None and "privacy_consent" in page:
        url, page, code = walk(nf, urllib.parse.urljoin(url, form_action(page)), dict(fields, privacy_consent="accepted"))
    users = users_by_email(token, new_email)
    u = users[0] if users else {}
    _, _, roles = admin(f"/users/{u['id']}/role-mappings/realm/composite", token) if u else (0, 0, [])
    check("hu02_sc1_google_creates_account_without_extra_form", bool(code) and len(users) == 1
          and u.get("firstName") == "Gabriela" and u.get("lastName") == "Quishpe" and u.get("email") == new_email
          and u.get("emailVerified") is True and "donor" in {r["name"] for r in roles}
          and (u.get("attributes") or {}).get("privacy_consent") == ["accepted"], f"code={bool(code)} user={u}")
    at = token_for(code, verifier) if code else {}
    check("google login token carries idp, donor role and consent", at.get("idp") == TEST_IDP
          and "donor" in (at.get("realm_access") or {}).get("roles", []) and at.get("privacy_consent") == ["accepted"], at.get("idp"))

    if u:
        member(token, u["id"], "yawar-donors")
        status = admin(f"/users/{u['id']}", service_token(), "DELETE")[0]
        check("ms-donors deletes an account that just signed up with Google",
              status == 204 and not users_by_email(token, new_email), status)

    # Scenario 2: the email already belongs to an account: it is linked (not duplicated) once its password is entered.
    pw = "Prueba-" + secrets.token_hex(6)
    for email, verified in ((verified_email, True), (unverified_email, False)):
        st, _, _ = admin("/users", token, "POST", {
            "username": email, "email": email, "enabled": True, "emailVerified": verified,
            "attributes": {"privacy_consent": ["accepted"]},
            "credentials": [{"type": "password", "value": pw, "temporary": False}]})
        check(f"pre-created {'verified' if verified else 'unverified'} local account", st == 201, st)

    def existing_login(email, password):
        claims = {"email": email, "email_verified": True, "given_name": "Luis", "family_name": "Tipan"}
        nf, url, page, code, verifier = google_login(claims, "sub-" + secrets.token_hex(4))
        if page is not None and "privacy_consent" in page:  # review profile: tick the consent, the rest is prefilled
            url, page, code = walk(nf, urllib.parse.urljoin(url, form_action(page)),
                                   dict(form_values(page), privacy_consent="accepted"))
        asks_password = page is not None and 'name="password"' in page
        before = bool(code)
        if asks_password:
            url, page, code = walk(nf, urllib.parse.urljoin(url, form_action(page)),
                                   {"username": email, "password": password})
        users = users_by_email(token, email)
        links = admin(f"/users/{users[0]['id']}/federated-identity", token)[2] if users else []
        return asks_password, before, code, users, [l.get("identityProvider") for l in links]

    asks, early, code, users, links = existing_login(verified_email, pw)
    check("hu02_sc2_google_links_existing_verified_account", asks and not early and bool(code) and len(users) == 1
          and links == [TEST_IDP], f"asks={asks} early={early} code={bool(code)} users={len(users)} links={links}")

    # Never linked automatically (pre-registration takeover): an unverified local account needs its password too,
    # and a wrong password links nothing.
    asks, early, code, users, links = existing_login(unverified_email, "Wrong-" + secrets.token_hex(6))
    check("hu02_sc2b_unverified_existing_account_is_not_auto_linked", asks and not early and not code
          and len(users) == 1 and not links, f"asks={asks} early={early} code={bool(code)} links={links}")


# --- HU-05: account deletion (YAW-41): ms-donors deletes the user with its service account -----------------
SERVICE_CLIENT = "ms-donors"
CONFIRM_FORM = "kc-deleteaccount-form"


def service_token():
    status, _, body = request(f"{KC}/realms/{REALM}/protocol/openid-connect/token", {
        "grant_type": "client_credentials", "client_id": SERVICE_CLIENT,
        "client_secret": os.environ.get("DONORS_KEYCLOAK_CLIENT_SECRET", "")})
    return json.loads(body)["access_token"] if status == 200 else None


def offered_self_deletion(username, password):
    """Signs in and asks Keycloak for kc_action=delete_account, as apps did before. True if it offers to delete."""
    _, nf = browser()
    url, page, _ = walk(nf, auth_url(pkce_pair()[1]))
    walk(nf, urllib.parse.urljoin(url, form_action(page)), {"username": username, "password": password})
    time.sleep(1.5)
    url, page, _ = walk(nf, auth_url(pkce_pair()[1]) + "&kc_action=delete_account")
    if page and 'name="password"' in page:
        _, page, _ = walk(nf, urllib.parse.urljoin(url, form_action(page)), {"password": password})
    return CONFIRM_FORM in (page or "")


def create_user(token, email, password):
    status, headers, _ = admin("/users", token, "POST", {
        "username": email, "email": email, "enabled": True, "emailVerified": True,
        "firstName": "Prueba", "lastName": "Quishpe", "attributes": {"privacy_consent": ["accepted"]},
        "credentials": [{"type": "password", "value": password, "temporary": False}]})
    assert status == 201, f"cannot create {email}: {status}"
    user = headers["Location"].rsplit("/", 1)[-1]
    member(token, user, "yawar-donors")
    return user


def service_account_checks(token):
    emails = [f"delete-{name}-{secrets.token_hex(4)}@example.test" for name in ("a", "b", "staff")]
    group = None
    try:
        _, headers, _ = admin("/groups", token, "POST", {"name": "delete-check-" + secrets.token_hex(4)})
        group = headers["Location"].rsplit("/", 1)[-1]
        _service_account_checks(token, group, *emails)
    finally:
        for email in emails:
            for u in users_by_email(token, email):
                admin(f"/users/{u['id']}", token, "DELETE")
        if group:
            admin(f"/groups/{group}", token, "DELETE")


def _service_account_checks(token, group, a_email, b_email, staff_email):
    client = admin(f"/clients?clientId={SERVICE_CLIENT}", token)[2][0]
    check("ms-donors is confidential and has only its service account", not client["publicClient"]
          and client["serviceAccountsEnabled"] and not client["standardFlowEnabled"]
          and not client["implicitFlowEnabled"] and not client["directAccessGrantsEnabled"]
          and not client["fullScopeAllowed"])
    account = admin(f"/clients/{client['id']}/service-account-user", token)[2]["id"]
    management = admin("/clients?clientId=realm-management", token)[2][0]["id"]
    _, _, granted = admin(f"/users/{account}/role-mappings/clients/{management}/composite", token)
    check("ms-donors holds no realm-management role", granted == [], granted)
    permissions = admin("/clients?clientId=admin-permissions", token)[2][0]["id"]
    authz = f"/clients/{permissions}/authz/resource-server"
    policies = [p["name"] for p in admin(f"{authz}/policy?permission=false&max=50", token)[2]]
    granted = [p["name"] for p in admin(f"{authz}/permission?max=50", token)[2]]
    check("two policies and three permissions, not duplicated by re-imports",
          sorted(policies) == ["ms-donors-client", "ms-donors-never"]
          and sorted(granted) == ["ms-donors-donors", "ms-donors-protected", "ms-donors-users"], f"{policies} {granted}")
    users = admin(f"{authz}/permission?name=ms-donors-users", token)[2]
    scopes = [s["name"] for s in admin(f"{authz}/permission/{users[0]['id']}/scopes", token)[2]] if users else None
    check("on all users ms-donors may only view", scopes == ["view"], scopes)
    joining = admin("/workflows?search=yawar-join-donors&exact=true", token)[2]
    check("every account created in Keycloak joins yawar-donors, by a workflow without condition, not a default group",
          len(joining) == 1 and joining[0]["on"] == "user-created" and not joining[0].get("if")
          and admin("/default-groups", token)[2] == [], joining)

    password = "Prueba-" + secrets.token_hex(6)
    a, b, staff = (create_user(token, e, password) for e in (a_email, b_email, staff_email))
    recruitment = admin("/roles/recruitment", token)[2]
    admin(f"/groups/{group}/role-mappings/realm", token, "POST", [recruitment])
    admin(f"/users/{staff}/groups/{group}", token, "PUT")
    check("kc_action=delete_account offers no deletion", not offered_self_deletion(a_email, password)
          and len(users_by_email(token, a_email)) == 1)

    service = service_token()
    check("ms-donors gets a token with its secret", service is not None)
    if not service:
        return

    def call(path, method="GET", payload=None):
        return admin(path, service, method, payload)[0]

    status, _, roles = admin(f"/users/{staff}/role-mappings/realm/composite", service)
    check("ms-donors reads a user and its effective roles, also those of a group", call(f"/users/{a}") == 200
          and status == 200 and "recruitment" in {r["name"] for r in roles}, f"{status} {roles}")
    for name, user in (("a user", a), ("itself", account)):
        status = call(f"/users/{user}/role-mappings/realm", "POST", [recruitment])
        check(f"ms-donors cannot map a role to {name} (403)", status == 403, status)
    realm_admin = admin(f"/clients/{management}/roles/realm-admin", token)[2]
    status = call(f"/users/{account}/role-mappings/clients/{management}", "POST", [realm_admin])
    check("ms-donors cannot give itself realm-admin (403)", status == 403, status)
    refused = (call(f"/users/{a}/groups/{group}", "PUT"), call("", "PUT", {"displayName": "x"}), call("/clients"),
               call(f"/users/{a}/impersonation", "POST"))
    check("ms-donors cannot join groups, change the realm, list clients or impersonate",
          refused == (403, 403, 403, 403), refused)

    deleted = call(f"/users/{a}", "DELETE")
    check("hu05_deleting_user_a_removes_a_and_nobody_else", deleted == 204 and not users_by_email(token, a_email)
          and len(users_by_email(token, b_email)) == 1 and len(users_by_email(token, staff_email)) == 1, deleted)
    again = call(f"/users/{a}", "DELETE")
    check("deleting it again answers 404 (a retry counts as done)", again == 404, again)


# --- YAW-41: what the ms-donors secret reaches. AD and staff accounts: nothing. ------------------------------
PROTECTED_GROUP = "yawar-protected"
STAFF_ROLES = [r for r in ROLES if r != "donor"]
# The other ways to be privileged: a role that carries a staff role, and administration of the realm.
MAPPED_ROLES = ["GG-YAW-" + r.upper() for r in STAFF_ROLES if r != "agent"]
MANAGEMENT_SAMPLE = ["view-users", "manage-users", "realm-admin"]


def member(token, user, group=PROTECTED_GROUP, wait=True):
    for _ in range(20 if wait else 1):  # the workflows run right after the event, on their own thread
        if group in [g["name"] for g in admin(f"/users/{user}/groups", token)[2]]:
            return True
        time.sleep(0.25)
    return False


def account_attempts(token, user):
    """Every change of an account that needs `manage` on it; deletion apart."""
    rep = admin(f"/users/{user}", token)[2]
    credential = next((c["id"] for c in admin(f"/users/{user}/credentials", token)[2] if c.get("id")),
                      secrets.token_hex(16))
    return {
        "link a federated identity": ("POST", "/federated-identity/google",
                                      {"identityProvider": "google", "userId": secrets.token_hex(8), "userName": "x"}),
        "unlink a federated identity": ("DELETE", "/federated-identity/google", None),
        "set a password": ("PUT", "/reset-password",
                           {"type": "password", "value": "Otra-" + secrets.token_hex(8), "temporary": False}),
        "remove a credential": ("DELETE", f"/credentials/{credential}", None),
        "disable credential types": ("PUT", "/disable-credential-types", ["password"]),
        "change the email": ("PUT", "", {**rep, "email": f"taken-{secrets.token_hex(4)}@example.test"}),
        "disable": ("PUT", "", {**rep, "enabled": False}),
        "require an action": ("PUT", "", {**rep, "requiredActions": ["UPDATE_PASSWORD"]}),
        "send a required-action email": ("PUT", "/execute-actions-email", ["UPDATE_PASSWORD"]),
        "send a verification email": ("PUT", "/send-verify-email", None),
        "revoke a consent": ("DELETE", "/consents/" + CLIENT, None),
        "end its sessions": ("POST", "/logout", None),
    }


def membership_attempts(token, user, group):
    """Group, role and impersonation requests: refused for any account, donors included."""
    protected = admin(f"/group-by-path/{PROTECTED_GROUP}", token)[2]["id"]
    management = admin("/clients?clientId=realm-management", token)[2][0]["id"]
    roles = admin(f"/users/{user}/role-mappings/realm", token)[2]
    return {
        "leave the protecting group": ("DELETE", f"/groups/{protected}", None),
        "join a group": ("PUT", f"/groups/{group}", None),
        "map a role": ("POST", "/role-mappings/realm", [admin("/roles/administrator", token)[2]]),
        "remove its roles": ("DELETE", "/role-mappings/realm", roles),
        "map a client role": ("POST", f"/role-mappings/clients/{management}",
                              [admin(f"/clients/{management}/roles/realm-admin", token)[2]]),
        "impersonate": ("POST", "/impersonation", None),
    }


def send(service, user, attempts):
    return {name: admin(f"/users/{user}{path}", service, method, body)[0]
            for name, (method, path, body) in attempts.items()}


def snapshot(token, user):
    rep = admin(f"/users/{user}", token)[2]
    listed = [sorted(x.get(key, "") for x in admin(f"/users/{user}/{path}", token)[2]) for path, key in (
        ("credentials", "id"), ("federated-identity", "identityProvider"), ("groups", "name"),
        ("role-mappings/realm/composite", "name"))]
    return [rep.get(k) for k in ("username", "email", "enabled", "federationLink", "requiredActions")] + listed


def refused(token, service, user):
    """For an account ms-donors must not reach: (what was not answered 403, whether the account is unchanged).
    Deletion is tried last and only if all the rest was refused: these checks also run on qa."""
    group = admin("/groups", token, "POST", {"name": "attempt-" + secrets.token_hex(4)})[1]["Location"]
    group = group.rsplit("/", 1)[-1]
    try:
        before = snapshot(token, user)
        statuses = send(service, user, {**account_attempts(token, user), **membership_attempts(token, user, group)})
        through = {name: status for name, status in statuses.items() if status != 403}
        if not through:
            status = admin(f"/users/{user}", service, "DELETE")[0]
            through = {} if status == 403 else {"delete": status}
        return through, snapshot(token, user) == before
    finally:
        admin(f"/groups/{group}", token, "DELETE")


def protection_checks(token):
    password = "Prueba-" + secrets.token_hex(6)
    privileged = [*STAFF_ROLES, *MAPPED_ROLES, *(f"realm-management/{r}" for r in MANAGEMENT_SAMPLE)]
    emails = {role: f"guard-{role.split('/')[-1]}-{secrets.token_hex(4)}@example.test" for role in [*privileged, "donor"]}
    client = "guard-agent-" + secrets.token_hex(4)
    group = None
    try:
        group = admin("/groups", token, "POST", {"name": "guard-" + secrets.token_hex(4)})[1]["Location"]
        group = group.rsplit("/", 1)[-1]
        _protection_checks(token, group, password, emails, client)
    finally:
        for email in emails.values():
            for u in admin(f"/users?username={urllib.parse.quote(email)}&exact=true", token)[2]:
                admin(f"/users/{u['id']}", token, "DELETE")
        for c in admin(f"/clients?clientId={client}", token)[2]:
            admin(f"/clients/{c['id']}", token, "DELETE")
        if group:
            admin(f"/groups/{group}", token, "DELETE")


def grant(token, user, role):
    """Gives a realm role, or the realm-management role of `realm-management/<name>`."""
    if "/" in role:
        management = admin("/clients?clientId=realm-management", token)[2][0]["id"]
        found = admin(f"/clients/{management}/roles/{role.split('/')[1]}", token)[2]
        return admin(f"/users/{user}/role-mappings/clients/{management}", token, "POST", [found])[0]
    return admin(f"/users/{user}/role-mappings/realm", token, "POST", [admin(f"/roles/{role}", token)[2]])[0]


def _protection_checks(token, group, password, emails, client):
    accounts = {role: create_user(token, emails[role], password) for role in emails}
    donor = accounts.pop("donor")
    admin("/clients", token, "POST", {"clientId": client, "publicClient": False, "serviceAccountsEnabled": True,
                                      "standardFlowEnabled": False})
    internal = admin(f"/clients?clientId={client}", token)[2][0]["id"]
    accounts["agent service account"] = admin(f"/clients/{internal}/service-account-user", token)[2]["id"]
    for name, user in accounts.items():
        grant(token, user, "agent" if name == "agent service account" else name)
    joined = [name for name, user in accounts.items() if member(token, user)]
    check(f"a local account given a privileged role joins {PROTECTED_GROUP} ({len(joined)}/{len(accounts)})",
          len(joined) == len(accounts), joined)

    service = service_token()
    if not service:
        check("ms-donors gets a token with its secret", False)
        return
    for name, user in accounts.items():
        through, unchanged = refused(token, service, user)
        check(f"ms-donors can do nothing to a local account: {name}", not through and unchanged,
              f"{through} unchanged={unchanged}")

    gid = admin(f"/group-by-path/{PROTECTED_GROUP}", token)[2]["id"]
    workflows = admin("/workflows?search=yawar-protect-staff&exact=true", token)[2]
    management = admin("/clients?clientId=realm-management", token)[2][0]["id"]
    expected = {f"user-role-granted({r})" for r in [*STAFF_ROLES, *MAPPED_ROLES]}
    expected |= {f"user-role-granted(realm-management/{r['name']})"
                 for r in admin(f"/clients/{management}/roles", token)[2]}
    triggers = set(workflows[0]["on"].split(" or ")) if workflows else set()
    check("the protecting workflow names every staff, GG-YAW and realm-management role and has no condition "
          "(it breaks AD import)", len(workflows) == 1 and triggers == expected
          and not workflows[0].get("if") and workflows[0].get("enabled", True), triggers ^ expected)
    service_accounts = [admin(f"/clients/{c['id']}/service-account-user", token)[2]["id"]
                        for c in admin("/clients", token)[2] if c.get("serviceAccountsEnabled")]
    among = [u for u in service_accounts if member(token, u, "yawar-donors", wait=False)]
    check(f"no service account is a member of yawar-donors (0 of {len(service_accounts)})",
          service_accounts and not among, among)
    permissions = admin("/clients?clientId=admin-permissions", token)[2][0]["id"]
    authz = f"/clients/{permissions}/authz/resource-server"
    found = admin(f"{authz}/permission?name=ms-donors-protected", token)[2]
    permission = found[0]["id"] if found else "missing"
    donor_role = admin("/roles/donor", token)[2]
    newcomer = {"username": f"x-{secrets.token_hex(4)}@example.test", "enabled": True,
                "attributes": {"privacy_consent": ["accepted"]}}
    newcomer["email"] = newcomer["username"]
    emails["newcomer"] = newcomer["email"]
    escapes = {name: admin(path, service, method, body)[0] for name, (method, path, body) in {
        "rename the group": ("PUT", f"/groups/{gid}", {"name": "other"}),
        "delete the group": ("DELETE", f"/groups/{gid}", None),
        "add a child group": ("POST", f"/groups/{gid}/children", {"name": "child"}),
        "give the group a role": ("POST", f"/groups/{gid}/role-mappings/realm", [donor_role]),
        "create a group": ("POST", "/groups", {"name": "other"}),
        "delete the workflow": ("DELETE", f"/workflows/{workflows[0]['id']}", None),
        "add a workflow": ("POST", "/workflows", {"name": "x", "on": "user-created", "steps": []}),
        "add a default group": ("PUT", f"/default-groups/{gid}", None),
        "delete the permission": ("DELETE", f"{authz}/permission/{permission}", None),
        "read the LDAP mappers": ("GET", "/components", None),
    }.items()}
    check("ms-donors cannot edit what protects the accounts (403)", set(escapes.values()) == {403}, escapes)

    provider = admin("/components?type=org.keycloak.storage.UserStorageProvider", token)[2]
    created = {name: admin("/users", service, "POST", {**newcomer, **extra})[0] for name, extra in {
        "plain": {}, "among the donors": {"groups": ["/yawar-donors"]}, "with staff roles": {"realmRoles": STAFF_ROLES},
        "as a directory account": {"federationLink": provider[0]["id"] if provider else "x"},
    }.items()}
    check("ms-donors cannot create accounts (403)", set(created.values()) == {403}
          and not users_by_email(token, newcomer["email"]), created)

    # Operations on the whole realm, which `manage` on all users would allow. A staff member stays signed in.
    victim = next(iter(accounts))
    password_login(emails[victim], password)
    sessions = admin(f"/users/{accounts[victim]}/sessions", token)[2]
    realm_wide = {name: admin(path, service, method)[0] for name, (method, path) in {
        "end a staff session": ("DELETE", f"/sessions/{sessions[0]['id'] if sessions else 'none'}"),
        "end every session": ("POST", "/logout-all"),
        "clear every lockout": ("DELETE", "/attack-detection/brute-force/users"),
    }.items()}
    check("ms-donors cannot end sessions or clear lockouts of the realm (403)", set(realm_wide.values()) == {403}
          and bool(sessions) and len(admin(f"/users/{accounts[victim]}/sessions", token)[2]) == len(sessions),
          f"{realm_wide} sessions={len(sessions)}")

    # Control: the same requests on a donor pass the authorization, so the 403 above are not malformed requests.
    statuses = send(service, donor, membership_attempts(token, donor, group))
    check("not even on a donor can ms-donors change groups or roles, or impersonate",
          set(statuses.values()) == {403}, statuses)
    statuses = send(service, donor, account_attempts(token, donor))
    check("on a donor, outside the protected group, the other requests are allowed",
          403 not in statuses.values() and statuses["set a password"] == 204
          and statuses["link a federated identity"] == 204 and not member(token, donor, wait=False), statuses)
    deleted = admin(f"/users/{donor}", service, "DELETE")[0]
    again = admin(f"/users/{donor}", service, "DELETE")[0]
    check("a donor is deleted, and deleting it again answers 404 (a retry counts as done)",
          (deleted, again) == (204, 404), (deleted, again))


if __name__ == "__main__":
    print(f"Keycloak {KC} realm {REALM}")
    tok = admin_token()
    configuration_checks(tok)
    pkce_login_checks(tok)
    registration_checks(admin_token())
    password_reset_checks(admin_token())
    google_checks(admin_token())
    service_account_checks(admin_token())
    protection_checks(admin_token())
    failed = [n for n, ok in results if not ok]
    print(f"\n{len(results) - len(failed)} passed, {len(failed)} failed")
    sys.exit(1 if failed else 0)
