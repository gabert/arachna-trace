package com.github.gabert.arachna.trace.review.compare;

import com.github.gabert.arachna.trace.review.recording.Call;

import java.util.Map;

/** One step of the compared call tree: a call before, now, or both. */
public final class Row {

    /** A value on both sides; null where it does not exist. */
    public record Change(String path, String before, String now) {
        public boolean differs() {
            return before == null ? now != null : !before.equals(now);
        }
    }

    /** An object the call was given. Each run counts its own objects, so the two identities differ. */
    public record Instance(String className, long idBefore, long idNow) {}

    /** Index of the enclosing row, -1 for an outermost call. */
    public final int parent;
    public final Call before;
    public final Call now;
    /** Identifies the method; the same for both versions of a renamed one. */
    public final String key;

    public Changes received = Changes.NONE;
    public Changes left = Changes.NONE;
    /** Parameters whose object ends up different, by their name. */
    public Map<String, Instance> changedParameters = Map.of();
    /** Objects the call changed, although it neither received nor returned them. */
    public Changes changedInside = Changes.NONE;

    public boolean codeChanged;
    /** The text of the code differs, but only in names of methods that were renamed or moved. */
    public boolean onlyNamesChanged;
    /** The match with the old method is likely, but its code was changed as well. */
    public boolean probablyMatched;
    /** The method exists in only one of the two source versions. */
    public boolean methodAdded;
    public boolean methodRemoved;
    /** This call or one below it differs in any way. */
    public boolean differsInside;
    /** This call itself differs, not only one below it. */
    public boolean differs;
    /** Changed code turned the same input into a different result. */
    public boolean starts;
    /** Changed code, but its input or a method it calls differs too: its own share cannot be separated. */
    public boolean mayStart;
    /** Same code, same input, different result, and no recorded call explains it. */
    public boolean unexplained;
    /** The same call exists on the other side, but at a different point. */
    public boolean moved;
    public boolean hasMissingValues;
    /** The user compares two requests that begin with different methods; only the calls inside are compared. */
    public boolean differentStart;
    /** Message of a new error that this method caught without failing itself. */
    public String caughtError;

    Row(int parent, Call before, Call now, String key) {
        this.key = key;
        this.parent = parent;
        this.before = before;
        this.now = now;
    }

    public Call either() {
        return now != null ? now : before;
    }

    /** Renamed, moved to another class, or called with other parameter types. */
    public boolean isMatched() {
        return onBothSides() && !differentStart && !before.methodKey().equals(now.methodKey());
    }

    public boolean onBothSides() {
        return before != null && now != null;
    }

    public boolean resultDiffers() {
        return left.different() > 0 || changedInside.different() > 0;
    }

    public boolean inputDiffers() {
        return received.different() > 0;
    }
}
