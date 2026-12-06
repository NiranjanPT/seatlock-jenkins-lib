/**
 * Wraps the body of every SeatLock step:
 * - on an error it records the current stage as the build's failing stage (the first failure wins, also inside
 *   parallel branches) and rethrows; notifySlack and buildSummary report it;
 * - it adds the body's wall-clock time to the stage's time (several steps in one stage add up). Each stage writes only
 *   its own variable (CI_TIME_<stage>), so parallel branches never overwrite each other's times.
 *
 *   ciStep { sh '...' }
 */
def call(Closure body) {
    String stage = env.STAGE_NAME ?: 'unknown'
    long start = System.currentTimeMillis()
    try {
        return body()
    } catch (err) {
        if (!env.CI_FAILED_STAGE) {
            env.CI_FAILED_STAGE = stage
        }
        throw err
    } finally {
        recordTime(stage, start, System.currentTimeMillis())
    }
}

/** env.CI_TIME_<stage> = "<first start ms>|<total ms>|<stage name>" */
void recordTime(String stage, long start, long end) {
    String key = 'CI_TIME_' + stage.replaceAll(/[^A-Za-z0-9]/, '_')
    String previous = env[key]
    long firstStart = start
    long total = end - start
    if (previous) {
        String[] parts = previous.split('\\|', 3)
        firstStart = parts[0] as long
        total += parts[1] as long
    }
    env[key] = "${firstStart}|${total}|${stage}".toString()
}
