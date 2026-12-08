"""离线生成交付清单、源码 ZIP 和 SHA-256 清单。"""

import hashlib
import subprocess
import tempfile
from pathlib import Path, PurePosixPath
from zipfile import ZIP_DEFLATED, ZipFile

from build_pptx import DELIVERY, PPTX, ROOT
from check_consistency import DEFAULT_TESTS, check


VIDEO = "docs/demo-backup.webm"
SOURCE_NAME = "源码.zip"
VIDEO_NOTE = "演示视频说明.md"
MANIFEST = "交付清单.md"
CHECKSUMS = "SHA256SUMS.txt"
SOURCE_ROOTS = {
    "cp-agent", "cp-business", "cp-common", "cp-gateway", "cp-knowledge",
    "data", "docs", "evals", "frontend", "prompts", "scripts", "tools",
}
ROOT_FILES = {
    ".gitignore", "README.md", "pom.xml", "docker-compose.yml",
    "开发框架与里程碑.md", "VERSION", "CHANGELOG.md",
}
EXCLUDED_DIRS = {".git", "target", "__pycache__", ".idea", ".vscode"}


def in_source(name):
    path = PurePosixPath(name)
    if path.parts[0] not in SOURCE_ROOTS | ROOT_FILES:
        return False
    if EXCLUDED_DIRS.intersection(path.parts) or path.parts[:3] == ("data", "standards", "_raw"):
        return False
    filename = path.name.lower()
    return not (
        filename.endswith((".mv.db", ".trace.db", ".lock.db", ".pyc", ".log", ".pem", ".key"))
        or filename == ".env" or filename.startswith(".env.")
    )


def source_files():
    if (ROOT / ".git").exists():
        raw = subprocess.check_output(
            ["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard"],
            cwd=ROOT,
        )
        names = raw.decode("utf-8").split("\0")
    else:
        # 解压后的源码包也可以重新构建交付件。
        names = [path.relative_to(ROOT).as_posix()
                 for directory in SOURCE_ROOTS for path in (ROOT / directory).rglob("*")
                 if path.is_file()]
        names.extend(ROOT_FILES)
    for name in sorted(set(filter(None, names))):
        path = ROOT / name
        if in_source(name) and path.is_file() and not path.is_symlink() and path.resolve().is_relative_to(ROOT):
            yield name, path


def video_note(path):
    path.write_text(
        "# 演示视频说明\n\n"
        "已有约三分钟的无声 WebM 回放，供临时兜底。交付版界面已调整，请以当前版本重录。"
        "项目目录内打开 [离线回放](../docs/demo-backup.webm)。"
        "单独收到交付包时，解压 `源码.zip` 后打开其中的 `docs/demo-backup.webm`。\n\n"
        "## 重录\n\n"
        "1. 执行 `powershell -File scripts/start-demo.ps1`，按脚本输出打开本地首页。\n"
        "2. 使用虚构会话，按 [三分钟演示脚本](../docs/demo-script.md)录制分级、缺项追问、拒答、引用和档案。"
        "只录应用窗口，保留可读的画面与步骤字幕。\n"
        "3. 导出约三分钟的无声 WebM，保存为 `docs/demo-backup.webm`。"
        "用本地浏览器完整播放，再重新生成交付包。\n",
        encoding="utf-8",
    )


def manifest(path, version):
    path.write_text(
        f"# {version} 交付清单\n\n"
        "| 文件 | 用途 | 如何验证 |\n|---|---|---|\n"
        f"| [{PPTX.name}]({PPTX.name}) | 十二页答辩演示与备注区讲稿 | 打开 PowerPoint，核对 12 页和三张可编辑原生图 |\n"
        f"| [{SOURCE_NAME}]({SOURCE_NAME}) | 工程源码、数据、脚本、文档与离线视频 | 解压后在根目录离线运行 `mvn -o test` |\n"
        f"| [{VIDEO_NOTE}]({VIDEO_NOTE}) | 录制规格与重录步骤 | 在源码包内打开 `docs/demo-backup.webm` |\n"
        f"| [{MANIFEST}]({MANIFEST}) | 文件索引与验证方法 | 核对本表五项，链接指向同一目录 |\n"
        f"| [{CHECKSUMS}]({CHECKSUMS}) | 核对其余四个交付件的完整性 | 用 `Get-FileHash -Algorithm SHA256` 逐项比对 |\n\n"
        "在工程根目录依次执行 `python tools/build_pptx.py`、"
        "`python tools/check_consistency.py`、`python tools/package_delivery.py` 可重建交付包。\n",
        encoding="utf-8",
    )


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def main():
    if not PPTX.is_file() or check(DEFAULT_TESTS):
        raise SystemExit("交付 PPTX 不存在或数字校验失败，请先重新生成")
    version = (ROOT / "VERSION").read_text(encoding="utf-8").strip()
    with tempfile.TemporaryDirectory(prefix=".package-", dir=DELIVERY) as directory:
        staging = Path(directory)
        source = staging / SOURCE_NAME
        with ZipFile(source, "w", ZIP_DEFLATED) as archive:
            for name, path in source_files():
                archive.write(path, name)
        with ZipFile(source) as archive:
            corrupt = archive.testzip()
            required = ROOT_FILES | {VIDEO, "tools/build_pptx.py", "docs/slides/outline.md"}
            missing = required - set(archive.namelist())
            if corrupt or missing:
                raise SystemExit(f"源码包损坏或缺少文件：{corrupt or '、'.join(sorted(missing))}")
        video_note(staging / VIDEO_NOTE)
        manifest(staging / MANIFEST, version)
        entries = [PPTX, source, staging / VIDEO_NOTE, staging / MANIFEST]
        (staging / CHECKSUMS).write_text(
            "".join(f"{digest(path)}  {path.name}\n" for path in entries),
            encoding="utf-8",
        )
        for name in (SOURCE_NAME, VIDEO_NOTE, MANIFEST, CHECKSUMS):
            target = DELIVERY / name
            action = "覆盖" if target.exists() else "生成"
            (staging / name).replace(target)
            print(f"{action} {target.name}  {target.stat().st_size} 字节")
    print(f"保留已校验文稿 {PPTX.name}  {PPTX.stat().st_size} 字节")


if __name__ == "__main__":
    main()
