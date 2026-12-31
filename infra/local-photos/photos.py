"""Local S3 only for writes. R2 is a read-only source, restricted by a key list."""

import argparse
import hashlib
import json
import os
import re
import secrets
import subprocess
import sys
import time
from pathlib import Path

import boto3
from botocore.config import Config
from botocore.exceptions import BotoCoreError, ClientError

home = Path.home() / ".bf" / "local-photos"
bucket = "bf-menu"
iam = home / "iam.json"
config = home / "catalog.properties"
endpoint = "http://127.0.0.1:28333"
uuid = r"[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}"
allowed = re.compile("tenants/" + uuid + "/products/" + uuid + r"\.jpg")


def key_ok(k):
    if not allowed.fullmatch(k):
        raise ValueError("Invalid product key")
    return k


def digest(data):
    return hashlib.sha256(data).hexdigest()


def export_keys(p):
    sql = """SELECT DISTINCT 'tenants/' || tenant_id || '/products/' ||
    split_part(image_url, '/', 6) || '.jpg' FROM products
    WHERE image_url ~ '^/api/v1/products/photos/[a-f0-9-]{36}$' ORDER BY 1"""
    lines = subprocess.check_output(
        [
            "docker",
            "exec",
            "bf-team-local-postgres-1",
            "psql",
            "-X",
            "-v",
            "ON_ERROR_STOP=1",
            "-U",
            "team_local_admin",
            "-d",
            "catalog_db",
            "-Atc",
            sql,
        ],
        text=True,
    ).splitlines()
    keys = [key_ok(line) for line in lines]
    if not keys:
        raise ValueError("No private product photo references found")
    with p.open("x", encoding="utf8") as f:
        f.writelines(k + "\n" for k in keys)
    print("Referenced private photos:", len(keys))


def client(access, secret, remote=None):
    if remote and not re.fullmatch(
        r"https://[a-f0-9]{32}\.r2\.cloudflarestorage\.com", remote
    ):
        raise ValueError("Invalid R2 endpoint")
    return boto3.client(
        "s3",
        endpoint_url=remote or endpoint,
        region_name="auto" if remote else "us-east-1",
        aws_access_key_id=access,
        aws_secret_access_key=secret,
        config=Config(
            signature_version="s3v4",
            s3={"addressing_style": "path"},
            proxies={},
            connect_timeout=4,
            read_timeout=12,
            request_checksum_calculation="when_required",
            response_checksum_validation="when_required",
            retries={"max_attempts": 1},
        ),
    )


def setup():
    home.mkdir(mode=0o700, parents=True, exist_ok=True)
    if not iam.exists():
        if config.exists():
            raise RuntimeError("Restore IAM first")
        identities = []
        for name, actions in [
            ("bootstrap", ["Admin", "List", "Read", "Write"]),
            ("catalog", ["Read:bf-menu", "Write:bf-menu"]),
        ]:
            identities.append(
                {
                    "name": name,
                    "credentials": [
                        {
                            "accessKey": secrets.token_hex(12),
                            "secretKey": secrets.token_hex(32),
                        }
                    ],
                    "actions": actions,
                }
            )
        with iam.open("x") as f:
            json.dump({"identities": identities}, f)
    entries = json.loads(iam.read_text())["identities"]
    app = entries[1]["credentials"][0]
    content = "access=" + app["accessKey"] + "\nsecret=" + app["secretKey"] + "\n"
    if not config.exists():
        with config.open("x") as f:
            f.write(content)
    if config.read_text() != content:
        raise RuntimeError("Local credential mismatch")
    compose("up", "-d", "--pull", "never")
    admin = local()
    for attempt in range(45):
        try:
            if not any(b["Name"] == bucket for b in admin.list_buckets()["Buckets"]):
                admin.create_bucket(Bucket=bucket)
            print("Local S3 ready")
            return
        except (ClientError, BotoCoreError):
            if attempt == 44:
                raise
            time.sleep(1)


def compose(*args):
    env = dict(os.environ, BF_LOCAL_IAM=str(iam))
    subprocess.run(
        [
            "docker",
            "compose",
            "-f",
            str(Path(__file__).with_name("compose.yaml")),
            *args,
        ],
        env=env,
        check=True,
    )


def local():
    cred = json.loads(iam.read_text())["identities"][0]["credentials"][0]
    return client(cred["accessKey"], cred["secretKey"])


def get(s, b, k):
    obj = s.get_object(Bucket=b, Key=key_ok(k))
    if obj["ContentLength"] > 5 * 1024 * 1024 or obj["ContentType"] != "image/jpeg":
        raise ValueError("Unexpected photo metadata")
    data = obj["Body"].read()
    if not data.startswith(b"\xff\xd8") or len(data) != obj["ContentLength"]:
        raise ValueError("Bad JPEG payload")
    return data, obj.get("Metadata", {})


def put(s, k, data, meta):
    try:
        if get(s, bucket, k) != (data, meta):
            raise ValueError("Conflicting local object")
        return "unchanged"
    except ClientError as err:
        if err.response["ResponseMetadata"]["HTTPStatusCode"] != 404:
            raise
    s.put_object(
        Bucket=bucket,
        Key=k,
        Body=data,
        ContentType="image/jpeg",
        Metadata=meta,
        IfNoneMatch="*",
    )
    if get(s, bucket, k) != (data, meta):
        raise ValueError("Verification failed")
    return "copied"


def run():
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "action",
        choices=[
            "up",
            "stop",
            "keys",
            "plan",
            "import-r2",
            "backup",
            "restore",
            "check",
        ],
    )
    parser.add_argument("path", nargs="?", type=Path)
    args = parser.parse_args()
    a, p = args.action, args.path
    if a == "up":
        return setup()
    if a == "stop":
        return compose("stop")
    if p is None:
        parser.error("key list or backup directory required")
    if a in ("keys", "backup") and p.resolve().is_relative_to(
        Path(__file__).resolve().parents[2]
    ):
        parser.error("Choose an output path outside the repository")
    if a == "keys":
        return export_keys(p)
    target = local()
    if a in ("plan", "import-r2", "check"):
        keys = sorted(
            {
                key_ok(k.strip())
                for k in p.read_text("utf-8-sig").splitlines()
                if k.strip()
            }
        )
        if a != "check":
            url = os.environ["BF_PHOTOS_ENDPOINT"]
            if not url:
                raise ValueError("Missing endpoint")
            source = client(
                os.environ["BF_PHOTOS_ACCESS"], os.environ["BF_PHOTOS_SECRET"], url
            )
            src = os.environ["BF_PHOTOS_BUCKET"]
    elif a == "backup":
        p.mkdir(mode=0o700, parents=True, exist_ok=False)
        keys = [
            key_ok(item["Key"])
            for page in target.get_paginator("list_objects_v2").paginate(
                Bucket=bucket, Prefix="tenants/"
            )
            for item in page.get("Contents", [])
            if not item["Key"].endswith("/")
        ]
    else:
        if (p / "manifest.json").resolve().parent != p.resolve():
            raise ValueError("Invalid manifest path")
        manifest = json.loads((p / "manifest.json").read_text())
        keys = [key_ok(k) for k in manifest]
    if not keys:
        raise ValueError("No photo keys")
    report = {}
    errors = total = 0
    for k in keys:
        try:
            if a == "plan":
                obj = source.head_object(Bucket=src, Key=k)
                if (
                    obj["ContentType"] != "image/jpeg"
                    or not 0 < obj["ContentLength"] <= 5242880
                ):
                    raise ValueError("Invalid photo")
                print(k, obj["ContentType"], obj["ContentLength"])
                total += obj["ContentLength"]
                continue
            if a == "import-r2":
                data, meta = get(source, src, k)
            elif a == "restore":
                if (p / k).resolve() != p.resolve() / k:
                    raise ValueError("Unexpected link")
                data = (p / k).read_bytes()
                meta = manifest[k]["metadata"]
                if (
                    digest(data) != manifest[k]["sha256"]
                    or not data.startswith(b"\xff\xd8")
                    or len(data) > 5242880
                ):
                    raise ValueError("Invalid backup")
            else:
                data, meta = get(target, bucket, k)
            status = "verified"
            if a == "backup":
                (p / k).parent.mkdir(exist_ok=True, parents=True)
                with (p / k).open("xb") as f:
                    f.write(data)
                report[k] = {"sha256": digest(data), "metadata": meta}
            elif a in ("import-r2", "restore"):
                status = put(target, k, data, meta)
            total += len(data)
            print(k, status, len(data), digest(data))
        except (ClientError, BotoCoreError, ValueError, OSError) as e:
            print(
                k,
                "ERROR",
                e.response["Error"]["Code"]
                if isinstance(e, ClientError)
                else type(e).__name__,
            )
            errors += 1
    if a == "backup" and not errors:
        (p / "manifest.json").write_text(json.dumps(report, indent=2))
    print("objects", len(keys), "bytes", total, "errors", errors)
    if errors:
        sys.exit(1)


if __name__ == "__main__":
    if os.name != "nt":
        os.umask(0o077)
    run()
