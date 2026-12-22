package com.upstack.flow

/** Salidas grabadas para [FakeGh], con la forma de las de gh-stack v0.1.1 y de la API de GitHub. */
object Samples {

    const val URL_A = "https://github.com/acme/shop/pull/11"
    const val URL_B = "https://github.com/acme/shop/pull/12"

    /** main ← feat/a (#11, draft) ← feat/b (#12), en feat/b. */
    val VIEW_TWO_LAYERS = """
        {"trunk":"main","currentBranch":"feat/b","branches":[
          {"name":"feat/a","isCurrent":false,"isMerged":false,"isQueued":false,"needsRebase":false,
           "pr":{"number":11,"url":"$URL_A","state":"OPEN"}},
          {"name":"feat/b","isCurrent":true,"isMerged":false,"isQueued":false,"needsRebase":false,
           "pr":{"number":12,"url":"$URL_B","state":"OPEN"}}
        ]}
    """.trimIndent()

    /** main ← feat/a (#11), en feat/a: una pila de una capa, como otra que tambien sale de main. */
    val VIEW_ONE_LAYER = """
        {"trunk":"main","currentBranch":"feat/a","branches":[
          {"name":"feat/a","isCurrent":true,"isMerged":false,"isQueued":false,"needsRebase":false,
           "pr":{"number":11,"url":"$URL_A","state":"OPEN"}}
        ]}
    """.trimIndent()

    /** La misma pila sin publicar todavia. */
    val VIEW_UNPUBLISHED = """
        {"trunk":"main","currentBranch":"feat/b","branches":[
          {"name":"feat/a","isCurrent":false,"isMerged":false,"isQueued":false,"needsRebase":false},
          {"name":"feat/b","isCurrent":true,"isMerged":false,"isQueued":false,"needsRebase":false}
        ]}
    """.trimIndent()

    val DETAILS_TWO_LAYERS = """
        {"data":{"repository":{
          "pr11":{"number":11,"title":"Domain","url":"$URL_A","state":"OPEN","isDraft":true,
                  "reviewDecision":null,"baseRefName":"main","additions":10,"deletions":2,"changedFiles":1,
                  "mergeable":"MERGEABLE","mergeStateStatus":"CLEAN",
                  "labels":{"nodes":[]},"commits":{"nodes":[]}},
          "pr12":{"number":12,"title":"API","url":"$URL_B","state":"OPEN","isDraft":false,
                  "reviewDecision":"REVIEW_REQUIRED","baseRefName":"feat/a","additions":5,"deletions":0,"changedFiles":2,
                  "mergeable":"MERGEABLE","mergeStateStatus":"CLEAN",
                  "labels":{"nodes":[{"name":"stack-final","color":"8250DF"}]},
                  "commits":{"nodes":[{"commit":{"statusCheckRollup":{"state":"SUCCESS"}}}]}}
        }}}
    """.trimIndent()

    /** [DETAILS_TWO_LAYERS] con #11 listo para review: las dos capas se pueden fusionar. */
    val DETAILS_READY = DETAILS_TWO_LAYERS.replace(""""isDraft":true""", """"isDraft":false""")

    /** [DETAILS_TWO_LAYERS] con los checks de #12 fallando. */
    val DETAILS_FAILING_CHECKS = DETAILS_TWO_LAYERS.replace(""""statusCheckRollup":{"state":"SUCCESS"}""", """"statusCheckRollup":{"state":"FAILURE"}""")

    /**
     * `gh pr checks 12 --json name,state,bucket,link,workflow,description,startedAt,completedAt` (sin las horas): un job de GitHub Actions
     * que falla (ejecucion 7001), un check de Vercel que falla, uno en marcha y uno que pasa.
     */
    val CHECKS_FAILING = """
        [
          {"bucket":"pass","description":"","link":"https://github.com/acme/shop/actions/runs/7001/job/9003","name":"lint","state":"SUCCESS","workflow":"build"},
          {"bucket":"pending","description":"","link":"https://github.com/acme/shop/actions/runs/7002/job/9002","name":"deploy-preview","state":"IN_PROGRESS","workflow":"preview"},
          {"bucket":"fail","description":"Deployment has failed","link":"https://vercel.com/acme/shop/AbC123","name":"Vercel","state":"FAILURE","workflow":""},
          {"bucket":"fail","description":"","link":"https://github.com/acme/shop/actions/runs/7001/job/9001","name":"test","state":"FAILURE","workflow":"build"}
        ]
    """.trimIndent()

    /** `gh run view 7001 --repo acme/shop --json jobs`: el job `test`, que falla en su tercer paso, y `lint`. */
    val RUN_7001_JOBS = """
        {"jobs":[
          {"completedAt":"2026-11-24T10:01:02Z","conclusion":"failure","databaseId":9001,"name":"test","startedAt":"2026-11-24T10:00:00Z",
           "status":"completed","url":"https://github.com/acme/shop/actions/runs/7001/job/9001","steps":[
            {"completedAt":"2026-11-24T10:00:01Z","conclusion":"success","name":"Set up job","number":1,"startedAt":"2026-11-24T10:00:00Z","status":"completed"},
            {"completedAt":"2026-11-24T10:00:02Z","conclusion":"success","name":"Run actions/checkout@v4","number":2,"startedAt":"2026-11-24T10:00:01Z","status":"completed"},
            {"completedAt":"2026-11-24T10:01:01Z","conclusion":"failure","name":"Run tests","number":3,"startedAt":"2026-11-24T10:00:02Z","status":"completed"},
            {"completedAt":"2026-11-24T10:01:01Z","conclusion":"success","name":"Post Run actions/checkout@v4","number":6,"startedAt":"2026-11-24T10:01:01Z","status":"completed"},
            {"completedAt":"2026-11-24T10:01:01Z","conclusion":"success","name":"Complete job","number":7,"startedAt":"2026-11-24T10:01:01Z","status":"completed"}]},
          {"completedAt":"2026-11-24T10:00:30Z","conclusion":"success","databaseId":9003,"name":"lint","startedAt":"2026-11-24T10:00:00Z",
           "status":"completed","url":"https://github.com/acme/shop/actions/runs/7001/job/9003","steps":[
            {"completedAt":"2026-11-24T10:00:01Z","conclusion":"success","name":"Set up job","number":1,"startedAt":"2026-11-24T10:00:00Z","status":"completed"},
            {"completedAt":"2026-11-24T10:00:29Z","conclusion":"success","name":"Run lint","number":2,"startedAt":"2026-11-24T10:00:01Z","status":"completed"},
            {"completedAt":"2026-11-24T10:00:30Z","conclusion":"success","name":"Complete job","number":3,"startedAt":"2026-11-24T10:00:30Z","status":"completed"}]}
        ]}
    """.trimIndent()

    /** `gh run view 7002 --repo acme/shop --json jobs`: `deploy-preview`, aun en marcha. */
    val RUN_7002_JOBS = """
        {"jobs":[
          {"completedAt":"0001-01-01T00:00:00Z","conclusion":"","databaseId":9002,"name":"deploy-preview","startedAt":"2026-11-24T10:00:00Z",
           "status":"in_progress","url":"https://github.com/acme/shop/actions/runs/7002/job/9002","steps":[
            {"completedAt":"2026-11-24T10:00:01Z","conclusion":"success","name":"Set up job","number":1,"startedAt":"2026-11-24T10:00:00Z","status":"completed"},
            {"completedAt":"0001-01-01T00:00:00Z","conclusion":"","name":"Deploy","number":2,"startedAt":"2026-11-24T10:00:01Z","status":"in_progress"}]}
        ]}
    """.trimIndent()

    /**
     * `gh run view --job 9001 --repo acme/shop --log`: gh ya no sabe de que paso es cada linea
     * (`UNKNOWN STEP`); los pasos se reparten por sus marcas y sus horas.
     */
    val JOB_9001_LOG = listOf(
        "\uFEFF2026-11-24T10:00:00.1000000Z Current runner version: '2.320.0'",
        "2026-11-24T10:00:00.2000000Z Complete job name: test",
        "2026-11-24T10:00:01.1000000Z ##[group]Run actions/checkout@v4",
        "2026-11-24T10:00:01.2000000Z with:",
        "2026-11-24T10:00:01.3000000Z ##[endgroup]",
        "2026-11-24T10:00:02.1000000Z ##[group]Run npm test",
        "2026-11-24T10:00:02.2000000Z npm test",
        "2026-11-24T10:00:02.3000000Z ##[endgroup]",
        "2026-11-24T10:01:01.1234567Z FAIL src/cart.test.ts",
        "2026-11-24T10:01:01.2234567Z   expected 3 items, got 2",
        "2026-11-24T10:01:01.3234567Z ##[error]Process completed with exit code 1.",
        "2026-11-24T10:01:01.4000000Z Post job cleanup.",
        "2026-11-24T10:01:01.5000000Z [command]/usr/bin/git version",
        "2026-11-24T10:01:01.6000000Z Cleaning up orphan processes",
    ).joinToString("\n", postfix = "\n") { "test\tUNKNOWN STEP\t$it" }

    /** `gh run view --job 9003 --repo acme/shop --log`: `lint`, que pasa. */
    val JOB_9003_LOG = listOf(
        "2026-11-24T10:00:00.1000000Z Current runner version: '2.320.0'",
        "2026-11-24T10:00:01.1000000Z ##[group]Run npm run lint",
        "2026-11-24T10:00:01.2000000Z npm run lint",
        "2026-11-24T10:00:01.3000000Z ##[endgroup]",
        "2026-11-24T10:00:28.1000000Z No problems found.",
        "2026-11-24T10:00:30.1000000Z Cleaning up orphan processes",
    ).joinToString("\n", postfix = "\n") { "lint\tUNKNOWN STEP\t$it" }

    /** `GhCommands.pullRequestStack`: stack #40 on `main`, with the pull requests [numbers] from the base up. */
    fun stack(vararg numbers: Int): String = numbers.withIndex().joinToString(
        ",", """{"data":{"repository":{"pullRequest":{"stack":{"number":40,"size":${numbers.size},"baseRefName":"main","entries":{"nodes":[""", "]}}}}}}",
    ) { (index, number) ->
        """{"position":${index + 1},"pullRequest":{"number":$number,"title":"PR $number","url":"https://github.com/acme/shop/pull/$number",
            "state":"OPEN","headRefName":"feat/$number","baseRefName":"main","isDraft":false}}"""
    }
}
