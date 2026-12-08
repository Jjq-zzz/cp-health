"""PDF → 纯文本提取（用于录入国家职业卫生标准条款）

用法：
    python tools/pdf2txt.py <pdf路径>                  # 全文
    python tools/pdf2txt.py <pdf路径> --pages 3-8      # 指定页范围
    python tools/pdf2txt.py <pdf路径> --grep 粉尘       # 只打含关键词的页

依赖：pypdf（已随本机 Python 3.11 安装）
"""
import argparse
import sys

from pypdf import PdfReader


def parse_pages(spec: str, total: int) -> range:
    lo, _, hi = spec.partition("-")
    start = max(1, int(lo))
    end = min(total, int(hi) if hi else start)
    return range(start, end + 1)


def main() -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    ap = argparse.ArgumentParser()
    ap.add_argument("pdf")
    ap.add_argument("--pages", default=None, help="如 3-8 或 5")
    ap.add_argument("--grep", default=None, help="只输出含该关键词的页")
    args = ap.parse_args()

    reader = PdfReader(args.pdf)
    total = len(reader.pages)
    pages = parse_pages(args.pages, total) if args.pages else range(1, total + 1)

    for i in pages:
        text = reader.pages[i - 1].extract_text() or ""
        if args.grep and args.grep not in text:
            continue
        # 清理常见提取噪声与页内重复的页眉
        lines = [ln.rstrip() for ln in text.splitlines()]
        print(f"\n========== PAGE {i}/{total} ==========")
        print("\n".join(lines).strip())
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
