package app.auralis

/** 遅れて実行する「再生」が、後から来た操作を上書きしないための世代番号。メインスレッド専用 */
class ResumeGate {
    private var generation = 0
    /** DAC切断前に再生中だったか */
    var wanted = false
        private set
    fun onDisconnect(wasPlaying: Boolean) { generation++; wanted = wanted || wasPlaying }
    /** 利用者が再生・停止・曲変更をしたら、予約中の再開は無効 */
    fun onUserRequest() { generation++; wanted = false }
    fun arm() = ++generation
    fun consume(token: Int): Boolean {
        if (token != generation || !wanted) return false
        wanted = false
        return true
    }
}
