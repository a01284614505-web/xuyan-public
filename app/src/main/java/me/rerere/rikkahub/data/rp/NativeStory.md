# Native RP choices and status

In the RP editor, enable Story choices and Story status under appearance. Enable MVU separately in the conversation extensions if variables should persist across turns. Interactive HTML and scripts can stay off.

Example assistant reply with an initial HP of 8

    The passage splits.
    <status>{"Location":"Tunnel","Torch":"60%"}</status>
    <choices>["Go east","Wait here"]</choices>
    <UpdateVariable><JSONPatch>[
      {"op":"test","path":"/HP","value":8},
      {"op":"delta","path":"/HP","value":-1}
    ]</JSONPatch></UpdateVariable>
    <StatusPlaceHolderImpl/>

The native buttons send the displayed string as a user turn. Typing another response remains possible. The original choice text stays in history. Rendering removes the marker only in the display copy. Completed MVU updates use the existing local message metadata.

Use one trailing choices or options block in the final text part, before any MVU updates. The JSON array gives exact strings. The line format trims surrounding spaces and removes optional list markers.

    <options>
    1. Go east
    2. Wait here
    </options>

Use 2–8 distinct single-line options, each up to 256 UTF-16 units. Commands, pipes, braces, markup, control characters and several URI schemes are rejected. Avoid code fences and think tags in this text part. Legacy small-tag templates retain their own draft and speaker behavior.

Static status, statusbar and stat_data tags accept a JSON object or lines such as HP: 7/10. Percentages, ratios and numeric {"value":7,"max":10} objects produce meters. Up to 16 fields appear. MVU state on the selected floor takes precedence over a static field with the same label.

Example MVU field rules

    {"/HP":{"type":"integer","min":0,"max":10},"/name":{"type":"string","maxLength":32},"/ready":{"type":"boolean"}}

Declare required JSON Pointer paths relative to stat_data. Undeclared paths remain open. Types are integer, number, string and boolean. Use {} to clear rules. Each floor must pass all constraints after applying its operations or the whole floor rolls back. The test operation compares the stored JSON element, including any descriptor wrapper. The existing replace, delta, add/insert, remove and move semantics apply. This is a bounded subset with legacy descriptor behavior. It does not interpret Zod, JavaScript or arbitrary HTML.
