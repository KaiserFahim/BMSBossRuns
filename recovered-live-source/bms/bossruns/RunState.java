/*
 * Decompiled with CFR 0.152.
 */
package bms.bossruns;

final class RunState {
    Phase phase = Phase.FIGHT;
    int lives;
    int seconds;
    final int totalLives;
    final int fightSeconds;
    final int winSeconds;
    final int failSeconds;
    boolean claimed;
    String reason = "";

    RunState(int n, int n2, int n3, int n4) {
        this.lives = this.totalLives = Math.max(1, n);
        this.seconds = this.fightSeconds = Math.max(1, n2);
        this.winSeconds = Math.max(1, n3);
        this.failSeconds = Math.max(1, n4);
    }

    boolean death() {
        if (this.phase != Phase.FIGHT) {
            return false;
        }
        this.lives = Math.max(0, this.lives - 1);
        if (this.lives == 0) {
            this.fail("Team lives exhausted");
        }
        return true;
    }

    boolean win() {
        if (this.phase != Phase.FIGHT) {
            return false;
        }
        this.phase = Phase.WIN;
        this.seconds = this.winSeconds;
        return true;
    }

    boolean fail(String string) {
        if (this.phase != Phase.FIGHT) {
            return false;
        }
        this.phase = Phase.FAIL;
        this.reason = string;
        this.seconds = this.failSeconds;
        return true;
    }

    void tick() {
        if (this.phase == Phase.CLOSED) {
            return;
        }
        if (--this.seconds <= 0) {
            if (this.phase == Phase.FIGHT) {
                this.fail("Time limit reached");
            } else {
                this.phase = Phase.CLOSED;
            }
        }
    }

    boolean claim() {
        if (this.phase != Phase.WIN || this.claimed) {
            return false;
        }
        this.claimed = true;
        return true;
    }

    boolean ended() {
        return this.phase != Phase.FIGHT;
    }

    static enum Phase {
        FIGHT,
        WIN,
        FAIL,
        CLOSED;

    }
}

