package com.aura.aura_ui.agentcore

import java.time.Instant

/**
 * The run as Markdown for a coding agent: the facts, then each step with its raw values in code
 * fences, then the system prompt. Pure.
 */
fun runMarkdown(run: RunLog, system: String?): String = buildString {
    appendLine("# AURA run ${run.id}")
    appendLine()
    appendLine("- Request: ${run.request}")
    appendLine("- Outcome: ${run.end?.name ?: "UNFINISHED"}")
    appendLine("- Model: ${run.model}")
    appendLine("- Started: ${Instant.ofEpochMilli(run.startMs)}; took ${run.durationMs} ms")
    appendLine("- Actions: ${run.actions}; model calls: ${run.modelCalls}; tokens: ${run.tokens}; failed steps: ${run.failedSteps}")
    run.answer?.let { appendLine("- Answer: $it") }
    appendLine()
    appendLine("## Steps")
    run.steps.forEachIndexed { i, step ->
        appendLine()
        appendLine("### ${i + 1}. [${step.kind}${if (step.ok) "" else ", FAILED"}] ${step.title}")
        appendLine("+${step.atMs - run.startMs} ms, took ${step.durationMs} ms" + (step.image?.let { ", screenshot ${it.name}" } ?: ""))
        step.box?.let { appendLine("pressed box (l,t,r,b fractions): $it") }
        step.details.forEach { (name, value) ->
            appendLine("$name:")
            appendLine("```")
            appendLine(value)
            appendLine("```")
        }
    }
    system?.let {
        appendLine()
        appendLine("## System prompt")
        appendLine("```")
        appendLine(it)
        appendLine("```")
    }
}
