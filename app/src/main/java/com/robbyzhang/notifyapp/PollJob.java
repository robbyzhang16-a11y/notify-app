package com.robbyzhang.notifyapp;
import android.app.job.*;
import android.content.*;
import java.util.concurrent.TimeUnit;

public final class PollJob extends JobService {
    static volatile boolean foreground=false;
    static void configure(Context c) {
        JobScheduler scheduler=c.getSystemService(JobScheduler.class);
        if(Store.endpoint(c).isEmpty()){scheduler.cancel(801);return;}
        if(scheduler.getPendingJob(801)!=null)return;
        scheduler.schedule(new JobInfo.Builder(801,new ComponentName(c,PollJob.class))
           .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(TimeUnit.MINUTES.toMillis(15))
           .setPersisted(true).build());
    }
    public boolean onStartJob(JobParameters p) {
        if(foreground||LiveService.running||Store.paused(this)||Store.endpoint(this).isEmpty())return false;
        Sync.WORK.execute(()->{if(!foreground&&!LiveService.running)Sync.pull(this);jobFinished(p,false);});
        return true;
    }
    public boolean onStopJob(JobParameters p){return false;}
}
