# Pipers Voice Seytio — Personal Voice Samples

Drop your personal Hindi voice sample audio files directly into this folder (`Voice/samples/`).

## Naming Guide (Auto-Detected by Pipers Voice Seytio)
- **Female / Girl voices**: `female_1.wav`, `girl_soft.mp3`, `woman_narrator.wav`
- **Male / Boy voices**: `male_1.wav`, `boy_deep.mp3`, `man_host.wav`
- **Group / Multi-speaker references** (optional): `group_mix.wav`

Supported formats: `.wav`, `.mp3`, `.m4a`, `.ogg`, `.flac`.
Even without naming prefixes, `build_seytio_voices.py` measures each sample's F0 pitch in Hz to auto-assign Female (>= 168 Hz) vs Male (< 168 Hz).

## Automatic Build
Every time you push audio files into `Voice/samples/`, GitHub Actions runs **Build Personal Piper Voice Pack** and publishes `seytio_voices_hi_pack.zip` + `seytio_manifest.json` directly to your repository Releases so the Android app downloads and sets them up automatically for offline use.
