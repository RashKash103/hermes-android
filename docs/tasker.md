# Tasker

The app works with [Tasker](https://tasker.joaoapps.com) both ways, using only Tasker's published
protocols (`TaskerIntent.java` and `TaskerPlugin.java` from tasker.joaoapps.com/code, and the Locale
plugin API that Tasker hosts). It uses no library from them.

## Hermes runs a task

Two phone tools of the hermes-android plugin (`phone.py`), answered like the others (device.md,
"Phone tools"), in the foreground or, from routines, in the background:

| Tool | Name | The phone answers |
| --- | --- | --- |
| `phone_tasker_tasks` | `tasker_tasks` | `{tasks: [{name, about}]}`: the tasks the user added, in their words |
| `phone_tasker_run` | `tasker_run` | `{task, finished, output?}` |

- **What Hermes can run.** Only the tasks the user adds in Settings > Hermes on this phone > Tasker,
  by exact name, with what each does. The setting is Off, Ask each time (the default) or Don't ask.
  Listing the tasks never asks, since it shows only what the user wrote.
- **Running a task.** The app sends `net.dinglisch.android.tasker.ACTION_TASK` to the installed
  Tasker package, by task name. The action, like `…ACTION_TASK_COMPLETE` and the prefs authority,
  is the same for the Play Store's `net.dinglisch.android.taskerm`: TaskerIntent builds them from
  the base package name. It
  needs Tasker's `net.dinglisch.android.tasker.PERMISSION_RUN_TASKS` (a runtime permission) and
  Tasker's "Allow External Access" (its prefs provider's `ext_access`).
- **What the task gets.** These local variables:
  - `%hermes_id`.
  - `%hermes_inputs`: the inputs as JSON.
  - `%hermes_<name>` for each input. Input names are lower case letters, digits and `_`, at most 10.
- **The result.** A task ends with this app's **Answer Hermes** action, whose result (Tasker
  variables filled in) goes back to Hermes as `output`. The answer matches the run by
  `%hermes_id`: 128 random bits, given only to that run.
- **A task without Answer Hermes.** It ends the wait when Tasker broadcasts the task's completion,
  with `finished: false`. If neither arrives within a minute, the result is the same.

## Tasker messages Hermes

The plugin action **Message Hermes** sends a message to the Main thread or a thread the user picks,
with Tasker's variables filled into its text. It goes through the bridge like a notification reply
(`POST /v1/sessions/{id}/messages`), with the same checks: no slash commands, nothing that would
answer an open approval.

With "Wait for the reply" on, the action runs synchronously:
- **How it waits.** It asks Tasker for up to 10 minutes. The app's worker sends with `wait_s` and
  then polls `GET /v1/sessions/{id}/reply` in 25-second waits, under the app's 30-second read
  timeout and the minute that proxies commonly allow.
- **What the task gets back.** The worker finishes the action with `%hermes_reply` and
  `%hermes_status`, or with `%errmsg` if it fails.

## Why the exported receiver is safe

Tasker can only fire a plugin through an exported receiver (`TaskerFireReceiver`), so any app on
the phone could call it. The receiver does as little as it can:
- **Message Hermes.** It sends only an action that carries this app's HMAC over what the user set
  up in `TaskerEditActivity`: the thread, the text before Tasker fills it in, and the wait. The key
  is 32 random bytes in the app's no-backup storage. Another app can't read Tasker's saved actions,
  so it has none to replay.
- **Answer Hermes.** It completes only a run that is waiting on that id.

## Testing

The emulator has no Tasker, which is paid. `android/faketasker` is a test double under its own
package (`io.github.rashkash103.faketasker`), which only the app's debug and minified builds know
(`BuildConfig.FAKE_TASKER`). It plays Tasker's part:
- It declares the run permission and answers the prefs query.
- It runs a task as if the task ended in Answer Hermes.
- It sets up and fires a Message Hermes, logging the variables that come back.

The e2e steps "Hermes runs a Tasker task…" and "Tasker's Message Hermes…" drive it.
