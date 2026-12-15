from pathlib import Path
import base64, hashlib
root = Path(__file__).resolve().parents[1]
data = base64.b64decode((root / "assets/scout_icon.jpg.b64").read_text().strip(), validate=True)
assert hashlib.sha256(data).hexdigest() == "03ab45c9f2b56a9bc1ab9f288465984baf8f5bcd0da20744de43978150550d0f", "Unexpected icon hash"
out = root / "Android/res/mipmap-nodpi/scout_icon.jpg"
out.parent.mkdir(parents=True, exist_ok=True)
out.write_bytes(data)
