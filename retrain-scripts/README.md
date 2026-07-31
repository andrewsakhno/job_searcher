# retrain-scripts

Host-side directory for the external LoRA training script invoked by the Retrain feature.

Bind-mounted into the `app` container at `/app/retrain-scripts` (see `docker-compose.yml`).

Usage:

1. `retrain.py` (LoRA fine-tune via `transformers`/`peft`) is already here — see its module
   docstring for the Ollama→Hugging Face model mapping and how to extend it.
2. In the UI: `/vacancies` → **Retrain** → inline settings row → set **Script Path** to the
   **container-side** path `/app/retrain-scripts/retrain.py` — not the host path.

The script is called as `<script> --dataset <jsonl> --base-model <model> --output <dir>`.
`--output` defaults to `./retrain-output`, which resolves to `/app/retrain-output` (WORKDIR `/app`)
and is bind-mounted back to `./retrain-output` on the host, so adapters survive container rebuilds.

## Runtime

Python 3 and the pip deps in `requirements.txt` (torch, transformers, peft, datasets, accelerate,
bitsandbytes) are baked into the app image — see `Dockerfile`. No host-side Python setup is needed.

The image ships the **CPU-only** torch wheel by default (smaller, more reliable to pull). For GPU
acceleration: rebuild with `docker compose build --build-arg TORCH_INDEX_URL=https://download.pytorch.org/whl/cu121`
(pick the cu-tag matching the host's driver) **and** uncomment the `deploy.resources.reservations.devices`
block on the `app` service in `docker-compose.yml` (requires an NVIDIA GPU + `nvidia-container-toolkit`
on the host). Without both, `retrain.py` runs on CPU, which works but is much slower.
