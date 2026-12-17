package j3.ui.chat

internal const val MERMAID_FLOW_SAMPLE = """flowchart TD
  A[Paste] --> B{Has pictures?}
  B -->|yes| C[Attach pictures]
  B -->|no| D(Has text?)
  C --> E[Insert text]
  D -->|yes| E"""

internal const val MERMAID_SEQUENCE_SAMPLE = """sequenceDiagram
  participant You
  participant j3
  participant Agent
  You->>j3: Send a message
  j3->>+Agent: Prompt
  Agent-->>j3: May I run the tests?
  Note over You,j3: Approval card
  You->>j3: Approve once
  j3->>Agent: Allowed
  deactivate Agent
  Agent-->>You: Answer"""

/**
 * A text with every construct the renderer draws, in the order of board `Markdown`: the dev command `p13 markdown`
 * draws it, and a test checks that it has each construct.
 */
const val MARKDOWN_SAMPLE: String = """# Keep the file name of a pasted image

The composer dropped the name when the clipboard held both a file and a bitmap. See [issue #41](https://example.com/issues/41) and the note[^1]. Plain links autolink: https://example.com/paste. The fix is in `src/paste/Names.kt:12`. `Paste()` is **bold**, *italic*, ~~struck~~. Open [Composer.kt](src/Composer.kt#L12).

## What changed

- [x] keep the name from the file list
- [ ] a test for a bitmap-only clipboard

1. read the file list first
2. fall back to `image.png`
   - nested lists keep their marks

| Case | Before | After |
|---|---|---|
| file + bitmap | name lost | **kept** |
| bitmap only | — | `image.png` |

```go
func Paste(name string) error {
    return store.Keep(name)
}
```

> [!NOTE]
> GitHub's alerts: Note, Tip, Important, Warning and Caution, each with its own colour and icon.

> [!WARNING]
> Pasting a folder still drops its name.

> An ordinary quote stays a grey bar.

<details open>
<summary>&lt;details&gt; folds, as on GitHub</summary>

The few HTML tags GitHub keeps: details, summary, br, sub, sup, kbd, img. Anything else is shown as text: <span>this</span>.

</details>

Keys: <kbd>⌘</kbd><kbd>K</kbd> · Emoji shortcodes: :rocket: · H<sub>2</sub>O and x<sup>2</sup>,<br>on a new line.

- Code in a list is highlighted too:

  ```kotlin
  fun keep(name: String) = name.ifEmpty { "image.png" }
  ```

```mermaid
$MERMAID_FLOW_SAMPLE
```

```mermaid
$MERMAID_SEQUENCE_SAMPLE
```

[^1]: Footnotes gather at the end of the message, each with a link back.
"""
