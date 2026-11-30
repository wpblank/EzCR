package pub.izumi.ezcr.model

import pub.izumi.ezcr.i18n.EzCrBundle

enum class BaselineKind { BRANCH, COMMIT }

data class ReviewBaseline(
    val ref: String,
    val kind: BaselineKind = BaselineKind.BRANCH
) {
    fun label(): String = when (kind) {
        BaselineKind.BRANCH -> if (ref.startsWith("refs/heads/")) ref.removePrefix("refs/heads/") else ref.removePrefix("refs/remotes/")
        BaselineKind.COMMIT -> EzCrBundle.msg("baseline.commit", ref.take(7))
    }

    fun labelAt(revision: String): String =
        if (kind == BaselineKind.BRANCH && revision.isNotEmpty()) "${label()} (${revision.take(7)})" else label()

    fun scopeKey(): String = if (kind == BaselineKind.COMMIT) "commit:$ref" else ref

    companion object {
        fun commit(hash: String) = ReviewBaseline(hash, BaselineKind.COMMIT)
        fun isFullHash(value: String) = FULL_HASH.matches(value)
        private val FULL_HASH = Regex("[0-9a-f]{40}|[0-9a-f]{64}")
    }
}
