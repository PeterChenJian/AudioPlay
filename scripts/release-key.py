# scripts/release-key.py v1.8.0 | author: Peter | copyright (c) 2026 Peter
# created: 2026-12-15T10:16:34+08:00
# updated: 2026-12-15T16:10:44+08:00
# desc: 按 PPlayer 的密钥库、密钥环和别名加载签名，发布前校验证书。

import argparse
import hashlib
import os
from pathlib import Path
import subprocess

import gi

gi.require_version("Secret", "1")
from gi.repository import GLib, Secret

ROOT = Path(__file__).resolve().parents[1]
KEYSTORE = Path.home() / ".local/share/PPlayer/signing/production.p12"
IDENTITY = "pplayer-production"
ALIAS = "pplayer"


def signing_environment():
    """读取 PPlayer 持久签名项，避免在命令参数或输出中传递口令。

    无参数。返回仅供 Java 签名工具使用的环境字典。
    读不到密钥库、密钥环或条目时抛出 SystemExit。
    """
    if not KEYSTORE.is_file():
        raise SystemExit(f"缺少生产密钥库 {KEYSTORE}，请恢复原件")
    schema = Secret.Schema.new("net.tech30.pplayer.Signing", Secret.SchemaFlags.NONE,
                               {"identity": Secret.SchemaAttributeType.STRING})
    try:
        password = Secret.password_lookup_sync(schema, {"identity": IDENTITY}, None)
    except GLib.Error:
        raise SystemExit("无法访问登录密钥环，请在已解锁的桌面会话中运行") from None
    if not password:
        raise SystemExit("登录密钥环缺少 PPlayer Production，请恢复原条目")
    return dict(os.environ, PPLAYER_SIGNING_INPUT=password)


def main():
    """检查 PPlayer 生产签名身份，传入 APK 时签署构建工作目录内的生产包。

    命令行参数 apk 为可选的待签名文件路径。返回 None。
    输入或指纹错误抛出 SystemExit，工具失败抛出 CalledProcessError，文件异常抛出 OSError。
    """
    parser = argparse.ArgumentParser()
    parser.add_argument("apk", nargs="?", type=Path)
    args = parser.parse_args()
    env = signing_environment()
    keytool = subprocess.check_output(["mise", "which", "keytool"], text=True).strip()
    cert = subprocess.check_output([keytool, "-exportcert", "-keystore", KEYSTORE,
                                    "-alias", ALIAS, "-storepass:env", "PPLAYER_SIGNING_INPUT"], env=env)
    digest = hashlib.sha256(cert).hexdigest()
    if digest != (ROOT / "docs/release-cert.sha256").read_text().strip():
        raise SystemExit("生产证书指纹不一致，已停止签名")
    print(f"密钥库 {KEYSTORE}\n密钥环 PPlayer Production\n别名 {ALIAS}\nSHA-256 {digest}", flush=True)
    if args.apk is None:
        return
    meta = dict(line.split("=", 1) for line in (ROOT / "version.properties").read_text().splitlines()
                if line.startswith("app."))
    expected = ROOT / "app/build-manual/work" / f"{meta['app.name']}-release-{meta['app.version']}.apk"
    if args.apk.resolve() != expected:
        raise SystemExit("只能签署当前版本工作目录中的生产包")
    sdk = Path(os.environ.get("ANDROID_HOME") or Path.home() / "android-sdk")
    subprocess.run([sdk / "build-tools/34.0.0/apksigner", "sign", "--ks", KEYSTORE,
                    "--ks-key-alias", ALIAS, "--ks-pass", "env:PPLAYER_SIGNING_INPUT",
                    "--key-pass", "env:PPLAYER_SIGNING_INPUT", "--v1-signing-enabled", "true",
                    "--v2-signing-enabled", "true", "--v3-signing-enabled", "true", expected],
                   env=env, check=True)


if __name__ == "__main__":
    main()
