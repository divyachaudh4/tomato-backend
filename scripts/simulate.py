"""Load simulator: moving riders, a stream of orders, and checks for double assignment.

python scripts/simulate.py --base http://localhost:8080 --orders 200 --riders 100
Needs EVAL_HOOKS=true on the server.
"""
import argparse
import asyncio
import hashlib
import hmac
import json
import math
import random
import statistics
import time
import uuid
from collections import defaultdict

import httpx

p = argparse.ArgumentParser()
p.add_argument("--base", default="http://localhost:8080")
p.add_argument("--orders", type=int, default=200)
p.add_argument("--riders", type=int, default=100)
p.add_argument("--seconds", type=float, default=120)
p.add_argument("--speed", type=float, default=150, help="rider m/s (sped up so deliveries finish)")
p.add_argument("--ignore", type=float, default=0.03, help="share of offers left to time out")
p.add_argument("--secret", default="whsec_aiopen_r2_test")
p.add_argument("--lat", type=float, default=18.52)
p.add_argument("--lng", type=float, default=73.85)
args = p.parse_args()

assigned = defaultdict(set)     # order -> riders that got a 200 on accept
carrying = defaultdict(set)     # rider -> orders in hand
ready_at, offered_at, delivered, problems, ignored = {}, {}, set(), [], set()
peak_load = 0


def auth(a):
    return {"Authorization": f"Bearer {a['token']}"}


async def call(c, method, url, actor=None, ok=(200, 201), **kw):
    if actor:
        kw["headers"] = auth(actor) | kw.get("headers", {})
    try:
        r = await c.request(method, url, **kw)
    except httpx.TransportError as e:
        problems.append(f"{method} {url} -> {type(e).__name__}")
        return httpx.Response(599, json={})
    if r.status_code not in ok:
        problems.append(f"{method} {url} -> {r.status_code} {r.text[:200]}")
    return r


async def rider_loop(c, rider, capacity, stop):
    global peak_load
    pos = [args.lat + random.uniform(-.02, .02), args.lng + random.uniform(-.02, .02)]
    rid, last_ping, last = rider["id"], 0, time.time()
    await asyncio.sleep(random.random())
    while not stop.is_set():
        now = time.time()
        stops = []
        if carrying[rid]:
            stops = (await call(c, "GET", f"/api/riders/{rid}/route", rider)).json().get("stops", [])
        if stops:
            s = stops[0]
            dy, dx = (s["lat"] - pos[0]) * 111000, (s["lng"] - pos[1]) * 111000 * math.cos(math.radians(pos[0]))
            dist, step = math.hypot(dx, dy), args.speed * (now - last)
            f = min(1, step / dist) if dist else 1
            pos = [pos[0] + (s["lat"] - pos[0]) * f, pos[1] + (s["lng"] - pos[1]) * f]
            if f == 1:
                new = "PICKED_UP" if s["type"] == "pickup" else "DELIVERED"
                r = await call(c, "POST", f"/api/orders/{s['order_id']}/status", rider, json={"status": new})
                if r.status_code == 200 and new == "DELIVERED":
                    carrying[rid].discard(s["order_id"])
                    delivered.add(s["order_id"])
        last = now
        if now - last_ping >= 5:
            await call(c, "POST", f"/api/riders/{rid}/location", rider, json={"lat": pos[0], "lng": pos[1]})
            last_ping = now
        for offer in (await call(c, "GET", f"/api/riders/{rid}/offers", rider)).json().get("offers", []):
            oid = offer["order_id"]
            offered_at.setdefault(oid, time.time())
            if offer["offer_id"] in ignored:
                continue
            if random.random() < args.ignore:
                ignored.add(offer["offer_id"])
                continue
            r = await call(c, "POST", f"/api/riders/{rid}/offers/{offer['offer_id']}/accept", rider,
                           ok=(200, 410, 409))
            if r.status_code == 200:
                assigned[oid].add(rid)
                carrying[rid].add(oid)
                peak_load = max(peak_load, len(carrying[rid]))
                if len(carrying[rid]) > capacity:
                    problems.append(f"rider {rid} over capacity")
        await asyncio.sleep(0.7)


async def place(c, i, rest, cust):
    await asyncio.sleep(i * args.seconds / args.orders)
    body = {"restaurant_id": rest["id"], "delivery": {
        "lat": args.lat + random.uniform(-.015, .015), "lng": args.lng + random.uniform(-.015, .015)}}
    key = {"Idempotency-Key": str(uuid.uuid4())}
    o = (await call(c, "POST", "/api/orders", cust, json=body, headers=key)).json()
    raw = json.dumps({"id": str(uuid.uuid4()), "type": "payment.succeeded",
                      "data": {"order_id": o["id"], "amount": o["total"]}}).encode()
    t = int(time.time())
    sig = hmac.new(args.secret.encode(), f"{t}.".encode() + raw, hashlib.sha256).hexdigest()
    await call(c, "POST", "/api/payments/webhook", content=raw, headers={"X-Signature": f"t={t},v1={sig}"})
    url = f"/api/orders/{o['id']}/status"
    await call(c, "POST", url, rest, json={"status": "ACCEPTED"})
    await call(c, "POST", url, rest, json={"status": "READY"})
    ready_at[o["id"]] = time.time()


async def main():
    limits = httpx.Limits(max_connections=200)
    async with httpx.AsyncClient(base_url=args.base, timeout=30, limits=limits) as c:
        a = (await c.post("/api/eval/actors", json={
            "riders": args.riders, "restaurants": 20, "customers": 50,
            "near": {"lat": args.lat, "lng": args.lng}, "rider_capacity": 2})).json()
        stop = asyncio.Event()
        riders = [asyncio.create_task(rider_loop(c, r, r["capacity"], stop)) for r in a["riders"]]
        await asyncio.sleep(2)
        started = time.time()
        await asyncio.gather(*(place(c, i, random.choice(a["restaurants"]), random.choice(a["customers"]))
                               for i in range(args.orders)))
        deadline = time.time() + 120
        while len(delivered) < args.orders and time.time() < deadline:
            await asyncio.sleep(1)
        stop.set()
        await asyncio.gather(*riders)
    double = sum(len(v) > 1 for v in assigned.values())
    waits = sorted(offered_at[o] - ready_at[o] for o in offered_at if o in ready_at)
    print(f"orders={args.orders} assigned={len(assigned)} delivered={len(delivered)} "
          f"elapsed={time.time() - started:.0f}s")
    print(f"double_assignments={double} peak_rider_load={peak_load} offers_ignored={len(ignored)}")
    if waits:
        print(f"ready->offer seen by rider: median={statistics.median(waits):.2f}s "
              f"p95={waits[int(len(waits) * .95)]:.2f}s max={waits[-1]:.1f}s")
    print(f"unexpected_responses={len(problems)}", *problems[:10], sep="\n  ")
    raise SystemExit(1 if double or problems or peak_load > 2 or len(assigned) < args.orders else 0)


asyncio.run(main())
