# Database

Exports are ordinary SQLite files (schema version 10), so any SQLite tool can open them. Decompress `.sqlite3.gz` files first. Times are in milliseconds since 1 January 1970 UTC, and days are counted from the same date in the phone's time zone.

| Table | Columns | Contents |
|---|---|---|
| `apps` | `id`, `applicationId` | Package name behind each `appId` |
| `usageStats` | `day`, `appId`, `timeUsed`, `hidden` | Time per app per day |
| `usageIntervals` | `beginTime`, `endTime`, `appId` | Every session. One that crosses midnight is a single row, and its time is split between both days in `usageStats` |
| `screenEvents` | `timestamp`, `eventType` | 15 screen on, 16 screen off, 17 locked, 18 unlocked |
| `lastUsed` | `appId`, `lastUsed` | When each app was last used |
| `colors` | `appId`, `color`, `priority` | Colours chosen in the app |

Databases that recorded browser history in an early version also keep `browserTabSessions` and `hostnames`.

For example, the ten most used apps:

```sql
SELECT a.applicationId, ROUND(SUM(u.timeUsed) / 3600000.0, 1) AS hours
FROM usageStats u JOIN apps a ON a.id = u.appId
GROUP BY a.id ORDER BY hours DESC LIMIT 10;
```
