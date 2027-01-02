from __future__ import annotations

import json
import time
from dataclasses import dataclass
from typing import Any

try:
    from google import genai
except ImportError:  # pragma: no cover - allows running pure unit tests without google-genai installed
    genai = None  # type: ignore[assignment]

from workspace_tools import WorkspaceTools


@dataclass
class AgentResult:
    text: str
    turns: int
    model: str


def create_client() -> Any:
    """Create a Google GenAI client using GEMINI_API_KEY from the environment."""
    if genai is None:
        raise RuntimeError("The 'google-genai' package is required to call the Gemini API.")
    return genai.Client()


def _call_with_retry(fn: Any, max_attempts: int = 3) -> Any:
    delay = 3.0
    last_exc: Exception | None = None
    for attempt in range(1, max_attempts + 1):
        try:
            return fn()
        except Exception as exc:  # noqa: BLE001
            last_exc = exc
            if attempt >= max_attempts:
                break
            time.sleep(delay)
            delay *= 2.0
    assert last_exc is not None
    raise last_exc


def run_structured_json(
    client: genai.Client,
    model: str,
    system_instruction: str,
    prompt: str,
    json_schema: dict[str, Any],
) -> dict[str, Any]:
    """Run a single-turn structured JSON interaction on the Interactions API."""
    interaction = _call_with_retry(
        lambda: client.interactions.create(
            model=model,
            system_instruction=system_instruction,
            input=prompt,
            response_format={
                "type": "text",
                "mime_type": "application/json",
                "schema": json_schema,
            },
        )
    )
    raw = (interaction.output_text or "").strip()
    if not raw:
        raise RuntimeError("Gemini returned empty structured JSON output.")
    return json.loads(raw)


def run_tool_agent(
    client: genai.Client,
    model: str,
    system_instruction: str,
    prompt: str,
    workspace: WorkspaceTools,
    max_turns: int = 18,
) -> AgentResult:
    """Run a multi-turn tool-calling agent loop using the Gemini Interactions API."""
    tools = workspace.tool_declarations()
    previous_id: str | None = None
    next_input: Any = prompt

    for turn in range(1, max_turns + 1):
        kwargs: dict[str, Any] = {
            "model": model,
            "system_instruction": system_instruction,
            "tools": tools,
            "input": next_input,
        }
        if previous_id:
            kwargs["previous_interaction_id"] = previous_id

        interaction = _call_with_retry(lambda kw=kwargs: client.interactions.create(**kw))
        previous_id = interaction.id

        steps = interaction.steps or []
        function_calls = [
            step for step in steps if getattr(step, "type", None) == "function_call"
        ]

        if not function_calls:
            return AgentResult(
                text=(interaction.output_text or "").strip(),
                turns=turn,
                model=model,
            )

        function_results: list[dict[str, Any]] = []
        for call in function_calls:
            args = call.arguments if isinstance(call.arguments, dict) else {}
            output, is_error = workspace.dispatch(call.name, args)
            function_results.append(
                {
                    "type": "function_result",
                    "call_id": call.id,
                    "name": call.name,
                    "result": output,
                    "is_error": is_error,
                }
            )

        next_input = function_results

    # Force a final summary turn without tools if max_turns was reached
    final_interaction = _call_with_retry(
        lambda: client.interactions.create(
            model=model,
            system_instruction=system_instruction,
            previous_interaction_id=previous_id,
            input="Você atingiu o limite de chamadas de ferramentas. Forneça agora sua resposta final consolidada.",
        )
    )
    return AgentResult(
        text=(final_interaction.output_text or "").strip(),
        turns=max_turns,
        model=model,
    )
