#!/usr/bin/env python3
"""LoRA fine-tuning script invoked by RetrainService.exportAndRunTraining().

Called as:
    retrain.py --dataset <jsonl> --base-model <model> --output <dir>

<jsonl>      one {"prompt": "...", "completion": "..."} object per line.
<model>      the Ollama tag the examples were originally scored with (e.g. "gemma3:4b"),
             mapped to an equivalent Hugging Face model id via MODEL_MAP below.
<dir>        receives the trained LoRA adapter (adapter_model.safetensors + adapter_config.json).

Exit code 0 = success (the examples are marked EXPORTED). Any other exit code, or an
uncaught exception, leaves them LABELED so the run can be retried.

Uses the GPU automatically if one is visible to the container (see docker-compose.yml's
optional GPU reservation block), otherwise falls back to CPU.
"""
import argparse
import json
import os
import sys

import torch
from datasets import Dataset
from peft import LoraConfig, TaskType, get_peft_model
from transformers import (
    AutoModelForCausalLM,
    AutoTokenizer,
    DataCollatorForSeq2Seq,
    Trainer,
    TrainingArguments,
)

# Ollama tag family -> Hugging Face model id. Extend as needed; an unmapped family raises
# a clear error rather than silently guessing the wrong architecture.
MODEL_MAP = {
    "gemma3": "google/gemma-3-4b-it",
    "gemma2": "google/gemma-2-9b-it",
    "gemma": "google/gemma-7b-it",
    "qwen2.5": "Qwen/Qwen2.5-7B-Instruct",
    "qwen2": "Qwen/Qwen2-7B-Instruct",
    "llama3.1": "meta-llama/Llama-3.1-8B-Instruct",
    "llama3": "meta-llama/Meta-Llama-3-8B-Instruct",
    "mistral": "mistralai/Mistral-7B-Instruct-v0.3",
    "phi3": "microsoft/Phi-3-mini-4k-instruct",
}


def resolve_hf_model_id(base_model: str) -> str:
    override = os.environ.get("RETRAIN_HF_MODEL_OVERRIDE")
    if override:
        return override
    family = base_model.split(":")[0].lower()
    if family in MODEL_MAP:
        return MODEL_MAP[family]
    if "/" in base_model:
        # Already looks like a Hugging Face repo id (org/name) — use it verbatim.
        return base_model
    raise ValueError(
        f"No Hugging Face mapping for Ollama model '{base_model}'. "
        f"Add it to MODEL_MAP in this script, or set RETRAIN_HF_MODEL_OVERRIDE=<hf-repo-id>."
    )


def load_examples(path: str) -> list:
    examples = []
    with open(path, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            obj = json.loads(line)
            if obj.get("prompt") and obj.get("completion"):
                examples.append(obj)
    if not examples:
        raise ValueError(f"Dataset '{path}' has no usable prompt/completion pairs")
    return examples


def build_dataset(examples: list, tokenizer, max_length: int) -> Dataset:
    input_ids_list, labels_list, attention_mask_list = [], [], []
    for ex in examples:
        prompt_ids = tokenizer(ex["prompt"], add_special_tokens=False)["input_ids"]
        completion_ids = tokenizer(ex["completion"], add_special_tokens=False)["input_ids"]
        completion_ids = completion_ids + [tokenizer.eos_token_id]

        # Loss is computed only over the completion tokens — the prompt is context, not target.
        input_ids = (prompt_ids + completion_ids)[:max_length]
        labels = ([-100] * len(prompt_ids) + completion_ids)[:max_length]

        input_ids_list.append(input_ids)
        labels_list.append(labels)
        attention_mask_list.append([1] * len(input_ids))

    return Dataset.from_dict({
        "input_ids": input_ids_list,
        "labels": labels_list,
        "attention_mask": attention_mask_list,
    })


def main():
    parser = argparse.ArgumentParser(description="LoRA fine-tune a local model on retrain examples")
    parser.add_argument("--dataset", required=True)
    parser.add_argument("--base-model", required=True)
    parser.add_argument("--output", required=True)
    parser.add_argument("--epochs", type=int, default=3)
    parser.add_argument("--learning-rate", type=float, default=2e-4)
    parser.add_argument("--batch-size", type=int, default=1)
    parser.add_argument("--max-length", type=int, default=1024)
    parser.add_argument("--lora-r", type=int, default=8)
    parser.add_argument("--lora-alpha", type=int, default=16)
    parser.add_argument("--lora-dropout", type=float, default=0.05)
    parser.add_argument("--load-in-4bit", action="store_true",
                         help="Quantize the base model with bitsandbytes (for larger models on limited VRAM)")
    args = parser.parse_args()

    hf_model_id = resolve_hf_model_id(args.base_model)
    device = "GPU" if torch.cuda.is_available() else "CPU"
    print(f"Base model: {args.base_model} -> {hf_model_id} (training on {device})", flush=True)

    examples = load_examples(args.dataset)
    print(f"Loaded {len(examples)} training example(s)", flush=True)

    tokenizer = AutoTokenizer.from_pretrained(hf_model_id)
    if tokenizer.pad_token is None:
        tokenizer.pad_token = tokenizer.eos_token

    model_kwargs = {"torch_dtype": torch.bfloat16 if torch.cuda.is_available() else torch.float32}
    if args.load_in_4bit:
        from transformers import BitsAndBytesConfig
        model_kwargs["quantization_config"] = BitsAndBytesConfig(
            load_in_4bit=True,
            bnb_4bit_compute_dtype=torch.bfloat16,
            bnb_4bit_quant_type="nf4",
        )
    model = AutoModelForCausalLM.from_pretrained(hf_model_id, device_map="auto", **model_kwargs)

    lora_config = LoraConfig(
        task_type=TaskType.CAUSAL_LM,
        r=args.lora_r,
        lora_alpha=args.lora_alpha,
        lora_dropout=args.lora_dropout,
        target_modules="all-linear",
    )
    model = get_peft_model(model, lora_config)
    model.print_trainable_parameters()

    dataset = build_dataset(examples, tokenizer, args.max_length)

    os.makedirs(args.output, exist_ok=True)
    training_args = TrainingArguments(
        output_dir=os.path.join(args.output, "checkpoints"),
        num_train_epochs=args.epochs,
        per_device_train_batch_size=args.batch_size,
        learning_rate=args.learning_rate,
        logging_steps=1,
        save_strategy="no",
        report_to=[],
    )
    trainer = Trainer(
        model=model,
        args=training_args,
        train_dataset=dataset,
        data_collator=DataCollatorForSeq2Seq(tokenizer, padding=True, label_pad_token_id=-100),
    )
    trainer.train()

    model.save_pretrained(args.output)
    tokenizer.save_pretrained(args.output)
    print(f"LoRA adapter written to {args.output}", flush=True)


if __name__ == "__main__":
    try:
        main()
    except Exception as exc:
        print(f"ERROR: {exc}", file=sys.stderr, flush=True)
        sys.exit(1)
