package io.olkkani.lolviewback.adapter.config

/** Fails startup on a template lacking a placeholder. The message must not include the URL. */
fun requirePlaceholders(
    property: String,
    template: String,
    vararg names: String,
) = names.forEach { require("{$it}" in template) { "$property must contain {$it}" } }
