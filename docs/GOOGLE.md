# Google sign-in

VibeCoder signs in to Google through Google Play services. Google recognises the app by its package name and signing certificate, so the source holds no client ID and no secret.

A build that Google does not know, such as one you signed yourself, asks for an [own client ID](#use-your-own-client-id) instead.

## Register the app

Use one Google Cloud project for every step.

1. [Create a project](https://console.cloud.google.com/projectcreate).
2. [Turn on the services](https://console.cloud.google.com/flows/enableapi?apiid=gmail.googleapis.com,calendar-json.googleapis.com,drive.googleapis.com,docs.googleapis.com,sheets.googleapis.com,gmailmcp.googleapis.com,calendarmcp.googleapis.com,drivemcp.googleapis.com,docsmcp.googleapis.com,sheetsmcp.googleapis.com,tasksmcp.googleapis.com).
3. [Set up the sign-in screen](https://console.cloud.google.com/auth/overview) as **External**. **Personal** works for one account only and cannot be changed later.
4. [Create a client](https://console.cloud.google.com/auth/clients) of type **Android** for each signing certificate, with **Use this client for an AI-powered agent** turned on.

   | Field | Value |
   | --- | --- |
   | Package name | `com.coding.assistant` |
   | SHA-1 | `B4:3C:BA:14:55:BD:0D:37:2F:81:99:BC:09:FF:5A:5D:79:D2:DB:4C` |

   For another certificate, read its SHA-1 with `keytool -printcert -jarfile app.apk`.
5. [Add test users](https://console.cloud.google.com/auth/audience). Their sign-in ends after 7 days until the app is published.

Publishing without a review shows a warning at sign-in and allows 100 users in total.

## Host the website

The [site](../site) folder holds the home page and the [privacy policy](../site/privacy.html). It is plain HTML with relative links, so any static host works.

- Google asks for a domain that you own, with both pages on it. A `github.io` address probably does not count.
- [Prove that you own the domain](https://search.google.com/search-console) with the account that owns the project.
- Keep the policy true: change it in the same pull request as anything that changes what leaves the device.

## Fill in the branding

[Branding page](https://console.cloud.google.com/auth/branding):

| Field | Value |
| --- | --- |
| App name | VibeCoder |
| Logo | [google-logo.png](media/google-logo.png) |
| Home page | `https://<domain>/` |
| Privacy policy | `https://<domain>/privacy.html` |
| Authorized domain | `<domain>` |

## Ask for the permissions

Add these on the [Data access page](https://console.cloud.google.com/auth/scopes). Every one starts with `https://www.googleapis.com/auth/`. The console shows which are sensitive or restricted.

| Permission | Reason to give |
| --- | --- |
| `gmail.modify` | The user asks the on-device assistant to find, summarise, label, draft and send email. Reading alone cannot label or send, and sending alone cannot find the message to answer. |
| `calendar.calendarlist.readonly` | Finds which of the user's calendars a request is about. |
| `calendar.events` | Reads the schedule and adds or changes events when the user asks. |
| `calendar.events.freebusy` | Finds free time for a meeting. |
| `drive.readonly` | The user asks for a file by topic or name. The assistant has to search files that it did not create, which `drive.file` does not allow. |
| `drive.file` | Saves new files that the user asked for. |
| `documents` | Reads and edits the document the user names. |
| `spreadsheets` | Reads and edits the spreadsheet the user names. |
| `tasks` | Reads and changes the user's to-do lists. |

For every permission, add: *The model runs on the device. Data goes directly between Google and the phone. There is no server, the developer cannot access the data, and it is never used for advertising or for training models.*

`drive.readonly` is the hardest to get approved. If Google refuses it, remove it from [ConnectorCatalog.kt](../app/src/main/java/com/coding/assistant/connectors/ConnectorCatalog.kt); the assistant then only finds files that it created.

## Record the video

Upload it to YouTube as **Unlisted**, in English. Use a test account without personal mail.

1. Show the app name and the home page with its privacy policy link.
2. Open **Settings > Connectors** and turn on Gmail. Show the whole consent screen with every permission readable.
3. Ask "Find the latest email from Anna and draft a reply". Approve the draft, then show it in Gmail.
4. Turn on Calendar. Ask "When am I free tomorrow?", then "Add lunch at 12". Show the event.
5. Turn on Drive, Docs, Sheets and Tasks, and use each once: find a file, save a new one, edit a document, edit a sheet, add a task.
6. Turn on flight mode and send a message, to show that the model runs on the phone.
7. Sign out of Gmail, then show where access is removed in the Google Account.

Then [submit for review](https://console.cloud.google.com/auth/verification).

## Use your own client ID

In **Settings > Connectors**, tap the key icon next to a Google service, follow the link and paste the client ID and secret of a **Desktop app** client. It is used in place of the built-in sign-in. To go back, open the dialog again and continue with both fields empty.
