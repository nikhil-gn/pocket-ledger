# Pocket Ledger

An Android app that reads bank statement PDFs **on your phone** and shows where your money went:
money in and out by category, month by month. Statement reading and categories work offline;
an optional on-device Qwen model handles merchants and layouts the rules don't know.
Nothing is uploaded anywhere.

## What's new in 0.3.2

- Statements whose rows are bordered boxes, with the date and amounts on the last line of a wrapped description, now read correctly. Before, each payment took the description of the payment below it. Made-up test: `layout_f_wrapped_bottom` (from `tools/make_wrapped_statement.py`).
- New categories: Groceries & household, Personal care, Household help, Home & maintenance, Kids & education, Health & medical, Fitness, Taxes & government, Gifts & donations, Transfers to my accounts, Transfers to family & friends, and Reversed payment.
- More shop-name rules (juice, ice cream, rice, bazaar, vegi, medicals, salon, hardware, tiffin and more), self transfers, term deposits and clearing-corporation SIP debits.
- A payment that failed and came back (same amount within a week, with a reversal or the same reference) is marked Reversed payment and kept out of spend and refunds.
- Smart sorting answers without randomness, reads replies leniently, asks again as plain text if a reply can't be read, and keeps the last run's questions and answers (You > Advanced). You > Test smart sorting asks about six made-up payees and shows exactly what the model said.
- Sort by payee: from Home's "need a category" card, unsorted payees with the biggest amounts first; one tap sorts every payment to a payee and remembers it, with Undo.
- Check smart sorting: from You, what smart sorting chose, to keep or change; Activity has a "Smart sorted" filter.

## What's new in 0.3.1

- Importing is fast again: the statement is saved with the rules first, and smart sorting then runs in the background with a notification. Home shows its progress, with a Sort later link; the notification has Stop.
- Smart sorting asks once per payee, not once per payment, and describes each payee briefly ("UPI to shop: …") instead of sending the bank's full text. Ten payees go in one question.
- Recurring payments are split into Bills & subscriptions and Transfers & savings, each with its own monthly total.
- Amounts show in whole rupees everywhere, rounded to the nearest rupee. Refunds show "Refund" as how they were paid.
- A second made-up test statement: `samples/peacock-lane-bank-statement-2026.pdf` (fictional Peacock Lane Bank, July to December 2026, a different layout, and 20 local payees that no rule knows). Made by `tools/make_second_statement.py`.

## What's new in 0.3.0 (release 2)

- Statements are saved under a bank account. The app suggests the bank and the account's last four digits from the statement, and you can pick an existing account or rename it. Accounts you had before are kept under "My account", which you can rename in You.
- A chip at the top of Home and Activity shows all accounts, one account, or one statement.
- You lists accounts with their statements: rename an account, move a statement to another account, or delete either.
- Fixing a category opens a sheet from the bottom. "Always use it for this payee" is on by default, and every change shows Undo for a few seconds, which also takes back the rule.
- Home has a recurring payments card: payments that go out about once a month for about the same amount, with the usual amount and when the next one is likely.
- Activity shows "No statements yet" with Add and sample buttons when nothing is saved; the category filter lists only categories that have payments; the row label no longer repeats (for example "Interest · Interest"); filter chips wrap onto a second line.

## What's new in 0.2.1

- Activity and You refresh every time you open them, so new statements show up straight away.
- Smart sorting downloads inside the app, in the background, with a progress notification. It resumes if the connection drops, and you can stop and continue it. Android's download service is no longer used; some phones refused the app's folder.
- When the download finishes, the payments that need a category are sorted automatically. You shows how many were sorted, with Undo.
- Rule fixes: bonuses and incentives count as salary, preschool and daycare fees as Education, health insurance paid through a bill-pay service as Insurance, local shops (provisions, milk, vegetables) as Groceries, holiday resorts as Travel, jewellers as Shopping.
- One count of payments that need a category everywhere, for the period shown. Payments to people that already count as transfers aren't included.
- You shows only the actions that make sense for the model's state. The period switch stays pinned at the top of Home.

## What's new in 0.2.0 (release 1 of the redesign)

- **Two tiers:** Money in and Money out on top; under them earnings, refunds and transfers in, and spend, investments and transfers out. Categories sit under those. Filter on either tier or both.
- **Periods:** Month, Quarter, Year or All on Home, and any of them as a filter in Activity.
- **UPI payee names:** shop payments (UPI P2M) count as spend, not transfers; person payments (P2A) stay transfers. Rows show clean names like "Apollo Pharmacy" with the bank narration one tap away.
- **New Home, Activity and You screens** in a pastel palette, with bottom navigation and no floating buttons. Add statement is the + in the top bar.
- **First launch:** a welcome screen with one action, plus a made-up sample statement to try first.
- **After import:** a plain summary, a balance check in words, and an offer to download smart sorting when payments are left unsorted.
- Saved rows are re-sorted once with the improved rules when you update (your own changes are kept).

## What it does

- **Import a PDF statement from any bank.** Use *Import PDF*, or "Open with / Share to Pocket Ledger"
  from your mail or files app. Password-protected PDFs ask for the password. Scanned PDFs are read
  with on-device text recognition (ML Kit).
- **Bank-agnostic reading.** The parser finds the table header (date, narration, withdrawal/debit,
  deposit/credit, balance, in any wording), reads each dated row, joins wrapped narration lines
  (including across page breaks), and uses the running balance to decide debit vs credit when the
  columns are missing or ambiguous. It handles newest-first statements, single "Amount + Dr/Cr"
  columns, signed amounts, `Cr`/`Dr` suffixes, Indian and western digit grouping, and day-first or
  month-first dates.
- **Categories that learn.** About 20 standard categories (Food & dining, Groceries, Rent, Travel,
  Fuel & transport, Bills, Subscriptions, Salary, Transfers, Cash, Fees...). Built-in rules go first,
  then Qwen for rows the rules don't cover. Tap any transaction to change its category and choose
  **Remember**: that merchant is labelled that way from then on, and earlier rows from it are fixed too.
- **Dashboard.** Money in / out / net for any period, a monthly in-vs-out bar chart, category
  breakdowns for money out and money in, and a category-by-month table. Tap anything to see the
  transactions behind it.
- **History grows.** Each statement adds to a local database. Overlapping statements don't double count.

## Phone requirements

| | Without Qwen | With Qwen |
|---|---|---|
| Android | 8.0 (API 26) or newer | same |
| CPU | 64-bit ARM (almost every phone since 2017) | same |
| RAM | any | 6 GB or more recommended |
| Storage | ~60 MB | plus ~1.6 GB for the model |

## Build and install

You need Android Studio (Ladybug or newer) or just JDK 17 + the Android SDK.

**Android Studio:** File > Open > this folder. Let Gradle sync, plug in your phone with USB debugging
on, and press Run.

**Command line:**

```
./gradlew :core:test            # statement-parsing tests on 5 made-up bank layouts
./gradlew :app:assembleDebug    # builds app/build/outputs/apk/debug/app-debug.apk
adb install app/build/outputs/apk/debug/app-debug.apk
```

Or copy the APK to the phone and open it (Android will ask you to allow installs from that app once).

**No computer set up for Android?** Push this folder to a private GitHub repository. The included
workflow (`.github/workflows/build-apk.yml`) builds the APK; download it from the run's *Artifacts*.

## The Qwen model

- Model: **Qwen2.5-1.5B-Instruct**, converted for Google's MediaPipe / LiteRT runtime (8-bit,
  1,280-token context, about 1.6 GB, Apache 2.0 licence), from the `litert-community` page on
  Hugging Face.
- It is **not bundled** in the APK (that would make a 1.6 GB app). Tap *You > Download* once
  on Wi-Fi; it downloads in the background with a notification. The link is editable under
  *You > Advanced* if the file moves.
- Alternatively download the `.task` file on a computer, copy it to the phone, and use
  *You > Import file*.
- The app works without the model: rules label most transactions, and anything left is marked
  Transfers / Other until you fix it or download Qwen. *You > Sort N payments now* runs it over
  older rows.

**Why MediaPipe (LLM Inference) as the runtime:** it is Google's maintained on-device LLM runtime
for Android, ships as one prebuilt Gradle dependency (no NDK or C++ build), uses the phone GPU when
available, and has ready-converted Qwen 2.5 models. llama.cpp would also work with Qwen GGUF files
but needs a native build and JNI glue. The model sits behind a small wrapper (`Qwen.kt`), so swapping
runtimes later is contained.

## Privacy

Statements, transactions and rules live in the app's private storage (`allowBackup` is off).
The only network use is the one-time model download. Delete everything from *Settings*.

## Project layout

```
core/   Pure Kotlin, no Android: statement parser, date/amount parsing, categories and learned
        rules, dashboard maths, Qwen prompts. Tested on the JVM with made-up PDFs.
app/    Android app: PDF text extraction (PdfBox-Android), OCR (ML Kit), Qwen (MediaPipe),
        SQLite storage, and screens built in code (Dashboard, Transactions, Settings).
tools/make_test_statements.py   Generates the fictional test statements.
samples/                        Those statements as PDFs, to try the app on your phone.
```

## Known limits

- Rows are checked against the running balance; the import summary says how many matched. If a
  statement shows a low match, spot-check it in Transactions.
- Credit card statements (no running balance) are read, but debit vs credit then relies on columns,
  `Cr`/`Dr` markers or signs.
- Qwen 1.5B is small: it is used only for short labelling and as a fallback reader, and its answers
  are checked against the category list and running balance.
