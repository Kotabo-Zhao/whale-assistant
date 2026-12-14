package io.deepseekharness.mobile.companion

internal object ClockRoute {
    private const val MIN_TARGETS = 1
    private const val MAX_TARGETS = 3
    private const val MAX_ROUNDS = 8
    private const val REQUIRED_CONFIRMATIONS = 2
    private const val WARM_FIRST_DELAY_MS = 150L
    private const val COLD_FIRST_DELAY_MS = 450L
    private const val NEXT_DELAY_MS = 250L

    private val ALLOWED_TARGETS = setOf("timer", "stopwatch")

    fun follow(
        targets: List<String>,
        warm: Boolean,
        observe: (String) -> Boolean?,
        select: (String) -> Unit,
        delay: (Long) -> Unit,
    ): List<String> {
        validateTargets(targets)

        val verified = ArrayList<String>(targets.size)
        val firstDelayMs = if (warm) WARM_FIRST_DELAY_MS else COLD_FIRST_DELAY_MS

        for (target in targets) {
            var selected = false
            var consecutiveTrue = 0
            var confirmed = false

            for (round in 0 until MAX_ROUNDS) {
                delay(if (round == 0) firstDelayMs else NEXT_DELAY_MS)
                when (observe(target)) {
                    true -> {
                        consecutiveTrue += 1
                        if (consecutiveTrue >= REQUIRED_CONFIRMATIONS) {
                            confirmed = true
                            break
                        }
                    }

                    false -> {
                        consecutiveTrue = 0
                        if (!selected && round < MAX_ROUNDS - 1) {
                            select(target)
                            selected = true
                        }
                    }

                    null -> {
                        consecutiveTrue = 0
                    }
                }
            }

            if (!confirmed) {
                return verified
            }
            verified.add(target)
        }

        return verified
    }

    private fun validateTargets(targets: List<String>) {
        if (targets.size !in MIN_TARGETS..MAX_TARGETS) {
            throw IllegalArgumentException(
                "targets 数量必须在 $MIN_TARGETS 到 $MAX_TARGETS 之间，当前为 ${targets.size}"
            )
        }
        for (i in targets.indices) {
            val target = targets[i]
            if (target !in ALLOWED_TARGETS) {
                throw IllegalArgumentException("不支持的时钟标签: $target")
            }
            if (i > 0 && targets[i - 1] == target) {
                throw IllegalArgumentException("相邻目标不能相同: $target")
            }
        }
    }
}