package io.github.llm4j.businessdrive.tasks;

import io.github.llm4j.agent.task.TaskRegistry;
import io.github.llm4j.businessdrive.Drive;

/** Every BusinessDrive task, working on one drive. */
public final class Tasks {

    private Tasks() {}

    /** Registers every task, each working on {@code drive}, in {@code registry}, and returns it. */
    public static TaskRegistry registry(Drive drive, TaskRegistry registry) {
        return registry
                .register(new CreditCheck(drive))
                .register(new NotifyOwner(drive))
                .register(new ReadSources(drive))
                .register(new PickFeature(drive))
                .register(new PlanPosts(drive))
                .register(new ChannelTrust(drive))
                .register(new Publish(drive))
                .register(new RecordDecline(drive))
                .register(new SelectAudience(drive))
                .register(new SendCampaign(drive))
                .register(new ProductBrief(drive))
                .register(new ProspectCheck(drive))
                .register(new SendOutreach(drive))
                .register(new PresentDraft(drive));
    }
}
