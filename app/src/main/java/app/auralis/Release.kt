package app.auralis

/** 更新確認・配布・投稿先はここだけで管理する */
object Release {
    const val REPO = "mahirugame/auralis"
    const val WEB = "https://github.com/$REPO"
    const val API = "https://api.github.com/repos/$REPO/releases?per_page=20"
    const val ATOM = "$WEB/releases.atom"
    /** server/feedback-worker.js を公開したらそのURLを入れる。空ならブラウザーでIssueを開く */
    const val FEEDBACK_RELAY = ""
}
