# Exploratory testing sessions

## EX-01 - Recover from document errors

**Priority** - High. **Preconditions** - Signed in, new project, a valid TXT and negative fixtures available. Use a standard desktop viewport.

**25-minute charter.** Spend 5 minutes finding the upload entry and loading the valid fixture. Spend 15 minutes exploring invalid upload, switching projects after feedback, and returning to a valid upload or generation attempt. Spend 5 minutes reviewing evidence. Evaluate visibility of system status, error recovery and consistency. Note whether feedback identifies the reason, an actionable remedy and what happened to the prior selection.

**Expected** - The user can distinguish pending, rejected and loaded states, locate a recovery action, and preserve the last valid document through errors.

## EX-02 - Understand approval and revision

**Priority** - High. **Preconditions** - Signed in as an owner. Have a disposable project and the decision inputs from MT-09.

**25-minute charter.** Spend 5 minutes finding where to propose a decision, 15 minutes walking through check, edit, submit, request revision and Inbox navigation, and 5 minutes reviewing evidence. At each step ask whether a first-time user would know the goal, notice the right control, connect it to the goal, and recognize success. Evaluate recognition over recall and visibility of status. If time allows, compare blocked approval in MT-08 with blocked submission in MT-09.

**Expected** - A first-time user can find the next action, distinguish local conflict evidence from review status, find the revision request and recognize its successful resubmission.

## Session record

| Field | Observation |
|---|---|
| Cycle, charter, tester and revision | 1, EX-01, Ilya Yakubski, 8edae5430ef5438f47721d8fa300261930ae9f85 |
| Environment, start/end time and actual duration | Edge, local demo, 22:30 - 22:40 (Vilnius time), 10 min |
| Paths explored, in order | Create new project - Load document - Load empty document - another project - main test project - Load document|
| Tasks completed, abandoned or requiring help | Easily found needed interface elements, uploaded a document and saw it is uploaded. When trying to upload an empty file, interface clearly says it is empty. There is no button for reload, so the one from browser should be used for reloading the page to try again. Goig to another project and returning to the previous one did not lead into valid file disappearance. Loading another valid file was not a problem |
| Coverage gaps and follow-up | All functionality of loading files was covered in this and previous MT tests. Probably the same fixes should be made for other error screens |

| Finding ID | Action and observed behavior | User impact | Heuristic or walkthrough question | Suggested change or follow-up | Evidence |
|---|---|---|---|---|---|
| 1 | Uploading an empty file leads into an error with message "The file is empty". It can be obvious that another attempt should be made, but for better clarity some additional message can be added | Some number of users can have difficulties with understanding how to act next | CAn the user understand how to fix that error? | Possibly - add "Reload the page and upload valid document" | 1-EX-1-1 |


| Field | Observation |
|---|---|
| Cycle, charter, tester and revision | 1, EX-02, Ilya Yakubski, 8edae5430ef5438f47721d8fa300261930ae9f85 |
| Environment, start/end time and actual duration | Edge, local demo, 22:45 - 23:00 (Vilnius time), 15 min |
| Paths explored, in order | Decisions - Create a proposal - filling the form, checking for conflicts, submitting - Approve the proposal - Create another proposal - filling the form, checking for conflicts, submitting - Notifications - Edit proposal - Decisions |
| Tasks completed, abandoned or requiring help | Easily found Decisions tab and filled the form. It was clearly understandable - what should every field be filled with, why Submit button is unavailable before conflict check. When clicked Approve, all the buttons for this particular proposal became unavailable and "Approved" appeared at the top. When I created another proposal with a conflict with the previous one that was approved, conflict check clearly said that there is a conflict and showed the first decision which had a contradiction with the new one. When I requested a revision, it was noticeable that all the proposal buttons for this one went unavailable until the proposal is changed, and "Edit proposal" button appeared. As a user, I would notice the red notification indicator, so it is easy to find out that a revision is needed. After making some changes and submitting once again it was clear that the proposal is again ready for approval, rejection or change request and all the buttons went available again |
| Coverage gaps and follow-up | Looks like there is nothing to change here |

| Finding ID | Action and observed behavior | User impact | Heuristic or walkthrough question | Suggested change or follow-up | Evidence |
|---|---|---|---|---|---|
| N/A | N/A | N/A | N/A | N/A | N/A |
