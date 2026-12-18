---
products: all
---

# Sync schedules

For each connection, you can select between three options that allow a sync to run. The three options for `Schedule Type` are:

| Schedule Setting | Definition |
|--|--| 
| Scheduled | Runs the syncs at the specified time interval (e.g. every 24 hours, every 2 hours) | 
| Cron | Runs the syncs based on the user-defined cron expression | 
| Manual | You are required to run the syncs manually | 

## Scheduled syncs

You can choose between the following scheduled options:

- Every 24 hours (most common)
- Every 12 hours
- Every 8 hours
- Every 6 hours
- Every 3 hours
- Every 2 hours
- Every 1 hour
- Every 30 minutes
- Every 15 minutes

The 30-minute and 15-minute options are available on plans that support syncs more than once an hour.

When you create a scheduled connection, Airbyte runs the first sync without waiting for the schedule interval. After that, Airbyte measures the interval from when it created the most recent scheduled sync job. A manual sync doesn't change when the next scheduled sync is due. For example, you set a connection to sync every 24 hours:

- **October 1, 2:01 PM**: The first scheduled sync starts.
- **October 2, 2:01 PM**: The next scheduled sync starts.
- **October 2, 5 PM**: You start a manual sync.
- **October 3, 2:01 PM**: The next scheduled sync is due, 24 hours after the previous scheduled sync.

## Cron Syncs

If you prefer more precision in scheduling your sync, you can also use CRON scheduling to set a specific time of day or month.

Airbyte uses the CRON scheduler from [Quartz](http://www.quartz-scheduler.org/documentation/quartz-2.3.0/tutorials/crontrigger.html). We recommend reading their [documentation](http://www.quartz-scheduler.org/documentation/quartz-2.3.0/tutorials/crontrigger.html) to understand the required formatting. You can also refer to these examples:

| Cron string          | Sync Timing                                            |
| -------------------- | ------------------------------------------------------ |
| 0 0 \* \* \* ?       | Every hour, at 0 minutes past the hour                 |
| 0 0 15 \* \* ?       | At 15:00 every day                                     |
| 0 0 15 \* \* MON,TUE | At 15:00, only on Monday and Tuesday                   |
| 0 0 0,2,4,6 \* \* ?  | At 12:00 AM, 02:00 AM, 04:00 AM and 06:00 AM every day |
| `0 0 0,15 * * ?`     | At 00:00 and 15:00 every day                           |

When setting up the cron expression, you will also be asked to choose a time zone the sync will run in.

## Manual Syncs

When the connection is set to replicate with `Manual` frequency, the sync will not automatically run.

To request a manual sync, click **Sync now** or use the API. Depending on your plan, you might need to wait after the most recent successful sync before you can start a manual sync.

## Sync Considerations

- Only one sync per connection can run at a time.
- If a sync is scheduled to run before the previous sync finishes, the scheduled sync will start after the completion of the previous sync.
- In Airbyte Cloud, Standard organizations can schedule syncs at most every 60 minutes. Plus organizations can schedule syncs at most every 15 minutes.
- On Cloud Pro and Enterprise Flex plans, if all committed data workers are in use, newly triggered syncs are queued until capacity is available. You can enable [on-demand capacity](/platform/cloud/managing-airbyte-cloud/manage-data-workers#on-demand-capacity) for critical connections so they always run on time.
- If a connection has a queued sync and its next scheduled run arrives, the newer scheduled run replaces the queued one. This ensures that when capacity frees up, the most recent data is synced rather than stale data from the original trigger.

:::note
For Scheduled or cron scheduled syncs, Airbyte guarantees syncs will initiate with a schedule accuracy of +/- 30 minutes.
:::
