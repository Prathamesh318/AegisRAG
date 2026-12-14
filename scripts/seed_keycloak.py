"""
Keycloak Seeder Script

Creates the `rebac-rag` realm, `rag-api` public client (with `sub` mapped to
`username` so JWT `sub` matches OpenFGA `user:<username>` tuples), realm roles
(`admin`, `user`), and the 5 test users (`alice`, `bob`, `charlie`, `dave`, `eve`).

Usage:
    python scripts/seed_keycloak.py
"""

import os
import sys
import httpx

KEYCLOAK_URL = os.getenv("KEYCLOAK_URL", "http://localhost:8443")
ADMIN_USER = os.getenv("KEYCLOAK_ADMIN", "admin")
ADMIN_PASSWORD = os.getenv("KEYCLOAK_ADMIN_PASSWORD", "admin")
REALM = os.getenv("KEYCLOAK_REALM", "rebac-rag")
CLIENT_ID = os.getenv("KEYCLOAK_CLIENT_ID", "rag-api")

TEST_USERS = [
    {"username": "alice", "email": "alice@example.com", "firstName": "Alice", "lastName": "Anderson", "password": "alice123", "roles": ["admin", "user"]},
    {"username": "bob", "email": "bob@example.com", "firstName": "Bob", "lastName": "Baker", "password": "bob123", "roles": ["user"]},
    {"username": "charlie", "email": "charlie@example.com", "firstName": "Charlie", "lastName": "Chen", "password": "charlie123", "roles": ["user"]},
    {"username": "dave", "email": "dave@example.com", "firstName": "Dave", "lastName": "Davis", "password": "dave123", "roles": ["user"]},
    {"username": "eve", "email": "eve@example.com", "firstName": "Eve", "lastName": "Evans", "password": "eve123", "roles": ["user"]},
]


def get_admin_token(client: httpx.Client) -> str:
    resp = client.post(
        f"{KEYCLOAK_URL}/realms/master/protocol/openid-connect/token",
        data={
            "client_id": "admin-cli",
            "username": ADMIN_USER,
            "password": ADMIN_PASSWORD,
            "grant_type": "password",
        },
    )
    resp.raise_for_status()
    return resp.json()["access_token"]


def ensure_realm(client: httpx.Client) -> None:
    r = client.get(f"{KEYCLOAK_URL}/admin/realms/{REALM}")
    if r.status_code == 404:
        r = client.post(
            f"{KEYCLOAK_URL}/admin/realms",
            json={"realm": REALM, "enabled": True},
        )
        r.raise_for_status()
        print(f"Created realm: {REALM}")
    else:
        r.raise_for_status()
        print(f"Realm exists: {REALM}")


def ensure_roles(client: httpx.Client) -> dict[str, dict]:
    roles: dict[str, dict] = {}
    for role_name in ("admin", "user"):
        r = client.get(f"{KEYCLOAK_URL}/admin/realms/{REALM}/roles/{role_name}")
        if r.status_code == 404:
            cr = client.post(
                f"{KEYCLOAK_URL}/admin/realms/{REALM}/roles",
                json={"name": role_name},
            )
            cr.raise_for_status()
            r = client.get(f"{KEYCLOAK_URL}/admin/realms/{REALM}/roles/{role_name}")
        r.raise_for_status()
        roles[role_name] = r.json()
    print("Ensured realm roles: admin, user")
    return roles


def ensure_client(client: httpx.Client) -> str:
    r = client.get(f"{KEYCLOAK_URL}/admin/realms/{REALM}/clients", params={"clientId": CLIENT_ID})
    r.raise_for_status()
    existing = r.json()
    if existing:
        client_uuid = existing[0]["id"]
        print(f"Client exists: {CLIENT_ID} ({client_uuid})")
    else:
        cr = client.post(
            f"{KEYCLOAK_URL}/admin/realms/{REALM}/clients",
            json={
                "clientId": CLIENT_ID,
                "enabled": True,
                "publicClient": True,
                "directAccessGrantsEnabled": True,
                "standardFlowEnabled": True,
                "redirectUris": ["http://localhost:8080/*", "http://localhost:3000/*"],
                "webOrigins": ["*"],
            },
        )
        cr.raise_for_status()
        r = client.get(f"{KEYCLOAK_URL}/admin/realms/{REALM}/clients", params={"clientId": CLIENT_ID})
        r.raise_for_status()
        client_uuid = r.json()[0]["id"]
        print(f"Created client: {CLIENT_ID} ({client_uuid})")

    # Ensure `sub` claim maps to `username` so jwt.getSubject() matches OpenFGA user:<username>
    mappers_resp = client.get(f"{KEYCLOAK_URL}/admin/realms/{REALM}/clients/{client_uuid}/protocol-mappers/models")
    mappers_resp.raise_for_status()
    if not any(m.get("name") == "username-as-sub" for m in mappers_resp.json()):
        mr = client.post(
            f"{KEYCLOAK_URL}/admin/realms/{REALM}/clients/{client_uuid}/protocol-mappers/models",
            json={
                "name": "username-as-sub",
                "protocol": "openid-connect",
                "protocolMapper": "oidc-usermodel-property-mapper",
                "config": {
                    "user.attribute": "username",
                    "claim.name": "sub",
                    "jsonType.label": "String",
                    "id.token.claim": "true",
                    "access.token.claim": "true",
                    "userinfo.token.claim": "true",
                },
            },
        )
        mr.raise_for_status()
        print("Added protocol mapper: username -> sub")
    return client_uuid


def ensure_users(client: httpx.Client, roles_by_name: dict[str, dict]) -> None:
    for user in TEST_USERS:
        r = client.get(f"{KEYCLOAK_URL}/admin/realms/{REALM}/users", params={"username": user["username"], "exact": "true"})
        r.raise_for_status()
        found = r.json()
        if found:
            user_id = found[0]["id"]
        else:
            cr = client.post(
                f"{KEYCLOAK_URL}/admin/realms/{REALM}/users",
                json={
                    "username": user["username"],
                    "email": user["email"],
                    "firstName": user["firstName"],
                    "lastName": user["lastName"],
                    "enabled": True,
                    "emailVerified": True,
                },
            )
            cr.raise_for_status()
            r = client.get(f"{KEYCLOAK_URL}/admin/realms/{REALM}/users", params={"username": user["username"], "exact": "true"})
            r.raise_for_status()
            user_id = r.json()[0]["id"]

        # Set permanent password
        pr = client.put(
            f"{KEYCLOAK_URL}/admin/realms/{REALM}/users/{user_id}/reset-password",
            json={"type": "password", "value": user["password"], "temporary": False},
        )
        pr.raise_for_status()

        # Assign realm roles
        role_payload = [{"id": roles_by_name[rn]["id"], "name": rn} for rn in user["roles"]]
        rr = client.post(
            f"{KEYCLOAK_URL}/admin/realms/{REALM}/users/{user_id}/role-mappings/realm",
            json=role_payload,
        )
        rr.raise_for_status()
        print(f"Seeded user: {user['username']} (roles={user['roles']})")


def main() -> None:
    with httpx.Client(timeout=15.0) as client:
        token = get_admin_token(client)
        client.headers["Authorization"] = f"Bearer {token}"
        ensure_realm(client)
        roles = ensure_roles(client)
        ensure_client(client)
        ensure_users(client, roles)
    print("Keycloak seeding complete.")


if __name__ == "__main__":
    try:
        main()
    except Exception as exc:
        print(f"Keycloak seeding failed: {exc}", file=sys.stderr)
        sys.exit(1)
