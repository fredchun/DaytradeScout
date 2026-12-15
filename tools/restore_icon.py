from pathlib import Path
import base64, hashlib
root = Path(__file__).resolve().parents[1]
data = base64.b64decode((root / "assets/scout_icon.jpg.b64").read_text().strip(), validate=True)
assert hashlib.sha256(data).hexdigest() == "595bf5645a1e050252c544661ba8e5ec74272424c380db9fc90d6278fa82ab10", "Unexpected icon hash"
out = root / "Android/res/mipmap-nodpi/scout_icon.jpg"
out.parent.mkdir(parents=True, exist_ok=True)
out.write_bytes(data)
