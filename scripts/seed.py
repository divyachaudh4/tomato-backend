"""Create the demo logins:  python scripts/seed.py https://your-app.onrender.com

Safe to run again: accounts that already exist are left as they are.
"""
import json
import sys
import urllib.error
import urllib.request

PASSWORD = "DemoPass123"
ROLES = ("customer", "restaurant", "rider")
LINE = "+" + "-" * 12 + "+" + "-" * 26 + "+" + "-" * 13 + "+"


def register(base, role):
    body = {"role": role, "name": f"Demo {role}", "email": f"{role}@demo.tomato", "password": PASSWORD}
    if role == "restaurant":
        body |= {"lat": 18.52, "lng": 73.85}
    request = urllib.request.Request(base + "/api/auth/register", json.dumps(body).encode(),
                                     {"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(request, timeout=90):  # a sleeping server can be slow to wake
            return True, "created"
    except urllib.error.HTTPError as error:
        if error.code == 409:
            return True, "already exists"
        return False, f"failed: HTTP {error.code} {error.read().decode(errors='replace')[:200]}"
    except (urllib.error.URLError, TimeoutError) as error:
        return False, f"cannot reach server: {error}"


def main():
    base = (sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8080").rstrip("/")
    print(f"\n  TOMATO | creating demo accounts\n  Server: {base}\n")
    ready = []
    for number, role in enumerate(ROLES, 1):
        ok, message = register(base, role)
        print(f"  [{number}/{len(ROLES)}] {role:<11} {'OK ' if ok else 'ERR'} {message}")
        if ok:
            ready.append(role)
    if ready:
        print(f"\n  {LINE}\n  | {'Role':<10} | {'Email':<24} | {'Password':<11} |\n  {LINE}")
        for role in ready:
            print(f"  | {role:<10} | {role + '@demo.tomato':<24} | {PASSWORD:<11} |")
        print(f"  {LINE}\n\n  API docs: {base}/docs\n")
    sys.exit(0 if len(ready) == len(ROLES) else 1)


if __name__ == "__main__":
    main()
