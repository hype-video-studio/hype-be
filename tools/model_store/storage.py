"""Local disk budgeting. A WSL distro's growing virtual disk also consumes its Windows volume."""
import os
import platform
import re
import shutil
import subprocess
from dataclasses import asdict, dataclass
from pathlib import Path

GIB = 1024 ** 3
RESERVE = GIB
WARN = 10 * GIB


@dataclass(frozen=True)
class Volume:
    name: str
    free: int
    total: int
    virtual: bool = False

    def public(self):
        return asdict(self)


def host_drive():
    """Called by the launcher once. Only the drive letter leaves the process."""
    if "microsoft" not in platform.release().lower():
        return ""
    try:
        location = subprocess.check_output(["wslpath", "-w", "/"], text=True, timeout=3)
        distro = location.strip().split("\\")[3]
        script = r"""
$ErrorActionPreference = 'Stop'
$distro = [Console]::In.ReadToEnd().Trim()
Get-ChildItem 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Lxss' |
  ForEach-Object {
    $p = Get-ItemProperty -LiteralPath $_.PSPath
    if ($p.DistributionName -eq $distro) {
      $root = $p.BasePath -replace '^\\\\\?\\',''
      if (Test-Path -LiteralPath $root -PathType Container) {
        [IO.Path]::GetPathRoot($root)
      }
    }
  }
"""
        result = subprocess.check_output([
            "/mnt/c/Windows/System32/WindowsPowerShell/v1.0/powershell.exe",
            "-NoLogo", "-NoProfile", "-NonInteractive", "-Command", script
        ], input=distro, text=True, timeout=8, stderr=subprocess.DEVNULL).strip()
        if re.fullmatch(r"[A-Za-z]:\\", result):
            return result[0].upper()
    except (IndexError, OSError, subprocess.SubprocessError):
        pass
    return ""


def local_path(value):
    """Wan has native paths even when the workspace runs in Linux."""
    if os.name != "nt" and re.match(r"^[a-zA-Z]:[\\/]", value):
        value = "/mnt/" + value[0].lower() + value[2:].replace("\\", "/")
    path = Path(value)
    if not path.is_absolute() or ".." in path.parts:
        raise ValueError("Local model root required")
    return path


def disk(root, drive):
    # Probe the parent of a new model directory without creating anything.
    target = root
    while not target.exists() and target.parent != target:
        target = target.parent
    if not target.is_dir():
        raise OSError("No model directory")
    local = shutil.disk_usage(target)
    native = re.match(r"^/mnt/([a-zA-Z])(?:/|$)", str(root))
    if native:
        if not Path("/mnt", native[1]).is_mount():
            raise OSError("Missing Windows drive")
        return Volume(native[1].upper() + ":", local.free, local.total)
    if "microsoft" in platform.release().lower() and os.name != "nt":
        if not re.fullmatch("[A-Z]", drive):
            raise OSError("Unknown WSL backing drive")
        physical = Path("/mnt", drive.lower())
        if not physical.is_mount():
            raise OSError("Unavailable WSL backing drive")
        host = shutil.disk_usage(physical)
        return Volume(drive + ":", min(host.free, local.free), min(host.total, local.total), True)
    return Volume(root.drive or "Local", local.free, local.total)


def space_state(free, additional, peak):
    if free < peak + RESERVE:
        return "SHORT"
    if free - additional < WARN:
        return "LOW"
    return "READY"


if __name__ == "__main__":
    print(host_drive())
