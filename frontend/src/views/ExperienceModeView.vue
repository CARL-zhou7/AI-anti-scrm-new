<template>
  <div class="home-layout">
    <h1>开始体验</h1>
    <div class="experience-cards">
      <RouterLink class="configuration-section" to="/configuration/watch" data-testid="experience-watch">
        <h2>观看演绎</h2>
        <p>选择场景与人物，观看双角色对话和逐轮解说。</p>
        <span>选择场景 →</span>
      </RouterLink>
      <RouterLink class="configuration-section" to="/configuration/reverse" data-testid="experience-reverse">
        <h2>AI反向演绎</h2>
        <p>在虚构情景中亲自撰写本轮台词，观察 AI 人物如何判断并回应。</p>
        <span>了解玩法 →</span>
      </RouterLink>
    </div>
  </div>
</template>

<style scoped>
.experience-cards { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:18px; margin-top:20px; }
.experience-cards a { display:grid; align-content:start; gap:10px; margin:0; padding:24px; color:inherit; text-decoration:none; }
.experience-cards a:is(:hover,:focus-visible) { border-color:var(--navy); background:var(--ice); }
.experience-cards h2,.experience-cards p { margin:0; }
.experience-cards span { color:var(--navy); font-weight:700; }
@media(max-width:640px) { .experience-cards { grid-template-columns:1fr; } }
</style>
