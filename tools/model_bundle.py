"""Package each model as a verified boundary/tag pair with its own manifest."""
from hashlib import sha256
from pathlib import Path

MODELS = {"refine.bin": b"HPLEX002", "tags.bin": b"HTAG0001"}
MANIFEST = "models.properties"
EXTRA_MODELS = ("ipadic", "unidic")


def resources(directory: Path, *, verify=True):
    """Verify the exact bytes to package. Accept both repo and make fit checksum files."""
    expected = {}
    if verify:
        for line in (directory / "SHA256SUMS").read_text(encoding="ascii").splitlines():
            digest, path = line.split()
            name = path.removeprefix("models/")
            if name not in MODELS or name in expected:
                raise ValueError(f"Unexpected or duplicate model: {path}")
            expected[name] = digest
    metadata = []
    result = {}
    for name, magic in MODELS.items():
        data = (directory / name).read_bytes()
        if not data.startswith(magic) or len(data) >= (1 << 31):
            raise ValueError(f"Unexpected model format or size: {name}")
        digest = sha256(data).hexdigest()
        if verify and expected.get(name) != digest:
            raise ValueError(f"Checksum mismatch or missing entry for {name}")
        result[name] = data
        metadata.append(f"{name}.size={len(data)}\n{name}.sha256={digest}\n")
    result[MANIFEST] = "".join(metadata).encode("ascii")
    return result


def bundled(directory: Path, custom=None):
    """Keep the original resource paths for JUMAN and --models replacements."""
    result = resources(custom or directory)
    for name in EXTRA_MODELS:
        for filename, data in resources(directory / name).items():
            result[f"{name}/{filename}"] = data
    return result
