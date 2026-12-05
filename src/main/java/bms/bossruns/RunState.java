package bms.bossruns;

/** Pure run lifecycle: one party-wide counter and one authoritative clock. */
final class RunState {
  enum Phase { FIGHT, WIN, FAIL, CLOSED }
  Phase phase=Phase.FIGHT;
  int lives, seconds;
  final int totalLives, fightSeconds, winSeconds, failSeconds;
  boolean claimed;
  String reason="";
  RunState(int lives,int fight,int win,int fail){
    this.lives=this.totalLives=Math.max(1,lives);this.seconds=this.fightSeconds=Math.max(1,fight);
    this.winSeconds=Math.max(1,win);this.failSeconds=Math.max(1,fail);
  }
  boolean death(){
    if(phase!=Phase.FIGHT)return false;
    lives=Math.max(0,lives-1);if(lives==0)fail("Team lives exhausted");return true;
  }
  boolean win(){if(phase!=Phase.FIGHT)return false;phase=Phase.WIN;seconds=winSeconds;return true;}
  boolean fail(String why){if(phase!=Phase.FIGHT)return false;phase=Phase.FAIL;reason=why;seconds=failSeconds;return true;}
  void tick(){if(phase==Phase.CLOSED)return;if(--seconds<=0){if(phase==Phase.FIGHT)fail("Time limit reached");else phase=Phase.CLOSED;}}
  boolean claim(){if(phase!=Phase.WIN||claimed)return false;claimed=true;return true;}
  boolean ended(){return phase!=Phase.FIGHT;}
}
