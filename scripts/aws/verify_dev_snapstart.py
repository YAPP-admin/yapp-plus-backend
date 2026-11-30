"""Verify the environment-scoped live version without reading credentials or changing AWS resources."""
import json
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid


def aws_json(*args):
    result = subprocess.run(["aws", *args, "--output", "json"], capture_output=True, text=True)
    if result.returncode:
        raise RuntimeError("AWS metadata query failed.")
    return json.loads(result.stdout)


def probe(api_id, region):
    if not re.fullmatch(r"[a-z0-9]+", api_id) or region != "ap-northeast-2":
        raise RuntimeError("Unexpected public API target.")
    base = f"https://{api_id}.execute-api.{region}.amazonaws.com"
    # A nonexistent random account performs the normal SQL authentication read,
    # returns 401, and never creates a login session or touches an existing user.
    payload = json.dumps({"loginId": "snapprobe" + uuid.uuid4().hex[:12], "password": uuid.uuid4().hex}).encode()
    request = urllib.request.Request(base + "/api/admin/auth/sessions", data=payload,
                                     headers={"Content-Type": "application/json"}, method="POST")
    started = time.perf_counter()
    for attempt in range(3):
        try:
            with urllib.request.urlopen(request, timeout=35):
                raise RuntimeError("Synthetic invalid login unexpectedly succeeded.")
        except urllib.error.HTTPError as error:
            if error.code == 401 and json.loads(error.read()).get("code") == "STAFF_AUTHENTICATION_FAILED":
                break
            if error.code in {429, 500, 502, 503, 504} and attempt < 2:
                time.sleep(2)
                continue
            raise RuntimeError("Database-backed authentication probe failed.") from None
        except urllib.error.URLError:
            if attempt == 2:
                raise RuntimeError("Public API connection failed.") from None
            time.sleep(2)
    elapsed_ms = round((time.perf_counter() - started) * 1000)
    with urllib.request.urlopen(base + "/v3/api-docs", timeout=35) as response:
        if response.status != 200 or "openapi" not in json.load(response):
            raise RuntimeError("Public OpenAPI probe failed.")
    return {"db_probe_status": 401, "db_probe_elapsed_ms": elapsed_ms, "db_probe_attempts": attempt + 1, "openapi_status": 200}


def verify(env, read=aws_json, http_probe=probe):
    targets = {("refs/heads/dev", "yappplus-dev"): "dev",
               ("refs/heads/main", "yappplus-prod"): "prod"}
    if env.get("DEPLOYMENT_ENVIRONMENT") == "dev":
        targets[("refs/heads/dev", "yappplus-prod")] = "prod"
    environment = targets.get((env.get("GITHUB_REF"), env.get("STACK_NAME")))
    if environment is None:
        raise RuntimeError("Unexpected deployment environment and branch pairing.")
    stack = "yappplus-" + environment
    enabled = env.get("ENABLE_API_SNAPSTART", "false")
    if enabled not in {"true", "false"}:
        raise RuntimeError("ENABLE_API_SNAPSTART must be true or false.")
    region = env.get("AWS_REGION")
    if region != "ap-northeast-2":
        raise RuntimeError("Unexpected AWS region.")
    outputs = read("cloudformation", "describe-stacks", "--stack-name", stack, "--region", region,
                   "--query", "Stacks[0].Outputs[?OutputKey=='ApplicationFunctionName'||OutputKey=='HttpApiId']")
    outputs = {row["OutputKey"]: row["OutputValue"] for row in outputs}
    name = outputs.get("ApplicationFunctionName")
    if name != stack + "-lambda":
        raise RuntimeError("Unexpected function target.")
    alias = read("lambda", "get-alias", "--function-name", name, "--name", "live", "--region", region,
                 "--query", "{version:FunctionVersion}")
    version = alias.get("version", "")
    if not re.fullmatch(r"[1-9][0-9]*", version):
        raise RuntimeError("live must point to a published version.")
    configuration = read("lambda", "get-function-configuration", "--function-name", name,
                         "--qualifier", version, "--region", region, "--query",
                         "{state:State,snapStart:SnapStart,runtime:Runtime,architectures:Architectures,"
                         "poolSuspension:Environment.Variables.SPRING_DATASOURCE_HIKARI_ALLOW_POOL_SUSPENSION}")
    if configuration.get("state") != "Active":
        raise RuntimeError("Published version is not Active.")
    snap = configuration.get("snapStart") or {}
    if enabled == "true":
        if snap.get("ApplyOn") != "PublishedVersions" or snap.get("OptimizationStatus") != "On":
            raise RuntimeError("Published version SnapStart optimization is not On.")
        if configuration.get("poolSuspension") != "true":
            raise RuntimeError("Checkpoint-safe Hikari suspension is not enabled.")
        if configuration.get("runtime") != "java21" or configuration.get("architectures") != ["x86_64"]:
            raise RuntimeError("Unexpected Lambda runtime or architecture.")
    elif snap.get("ApplyOn") not in {None, "None"} or snap.get("OptimizationStatus") not in {None, "Off"}:
        raise RuntimeError("SnapStart is unexpectedly enabled.")
    result = {"version": version, "snapstart": snap.get("OptimizationStatus", "Off")}
    result.update(http_probe(outputs.get("HttpApiId", ""), region))
    return result


if __name__ == "__main__":
    try:
        print(json.dumps(verify(os.environ)))
    except Exception:
        # AWS responses/environment can contain secrets: never dump them or request bodies.
        print("API SnapStart/database verification failed. Inspect scoped deployment metadata.", file=sys.stderr)
        sys.exit(1)
