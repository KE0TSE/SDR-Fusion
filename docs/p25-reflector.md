# P25 reflector radio names

In **Streaming**, edit a **P25 Reflector** connector. Check the selected channel and alias list, turn on **Publish radio aliases**, and save. This setting is off by default. Anyone with access to that reflector's HTTP directory can download the named radios for the selected system and list, including radios that have never used a forwarded talkgroup.

Each request reads the current assignments and observations from VCE. An exact radio name in the assigned list wins. Otherwise, VCE uses the last nonblank talker alias retained for that radio on the same P25 system, including observations at other sites on that system. There is no age cutoff. Reassigned radios may carry an old name until the next observation or a manual correction.

Only named radios appear. The connector skips conflicting assignments, range expansion, ID placeholders and foreign or unresolved subscriber identities. A numeric name like “51” is valid for radio 720001. The number 720001 alone is its ID.

## Directory format

While publication is active, `P25Hosts.json` includes the top-level field `"aliases":"P25Aliases.json"`. The sibling file contains a complete snapshot keyed by decimal radio ID.

```json
{"system":"p25:abcde:123","aliases":{"720001":"Engine 51","720002":"Dispatch"}}
```

An unresolved system returns an empty snapshot. Turning publication off removes the advertisement and endpoint. Consumers control when they refresh previously downloaded names. The P25 voice packets and their timing are unchanged.
