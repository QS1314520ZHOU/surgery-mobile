import { Component, OnInit, OnDestroy, inject } from '@angular/core';
import { Router, RouterLink, NavigationEnd } from '@angular/router';
import { Subscription, filter } from 'rxjs';
import { IconComponent } from './icon.component';
import { ApiService } from './api.service';
import { UnreadService } from './unread.service';
import { BadgeCountPipe } from './format.pipe';

@Component({
  selector:'app-bottom-nav',
  imports:[RouterLink, IconComponent, BadgeCountPipe],
  template:`
  <nav class="bottom-nav" aria-label="主导航">
    @for (item of items; track item.path) {
      <a [routerLink]="item.path" [class.active]="isActive(item.path)"
         [attr.aria-current]="isActive(item.path) ? 'page' : null"
         [attr.aria-label]="item.path==='/messages' && unread>0 ? '消息，'+unread+' 条未读' : item.label">
        <span class="nav-icon"><ui-icon [name]="item.icon" />
          @if (item.path==='/messages' && unread>0) { <span class="nav-badge" aria-hidden="true">{{ unread | badgeCount }}</span> }
        </span>{{ item.label }}
      </a>
    }
  </nav>`,
  styles:[`:host{display:contents}.nav-icon{position:relative;display:flex;justify-content:center;margin-bottom:3px}.nav-icon ui-icon{width:20px;height:20px}`]
})
export class BottomNavComponent implements OnInit, OnDestroy {
  private router=inject(Router); private api=inject(ApiService); private unreadSvc=inject(UnreadService);
  // 角标全量同步只在本次会话首次挂载时拉一次；之后靠 UnreadService
  // （消息页/首页拉取、实时轮询都会更新）维持，避免每切一页重复请求消息列表。
  private static badgeSynced=false;
  unread=0; private subs=new Subscription(); private url=this.router.url;
  items=[
    {path:'/',label:'首页',icon:'home'},
    {path:'/surgeries',label:'手术',icon:'clipboard'},
    {path:'/messages',label:'消息',icon:'message'},
    {path:'/settings',label:'我的',icon:'user'},
  ];
  ngOnInit(){
    this.unread = this.unreadSvc.count;
    this.subs.add(this.unreadSvc.count$.subscribe(n=>this.unread=n));
    this.subs.add(this.router.events.pipe(filter(e=>e instanceof NavigationEnd))
      .subscribe(()=>this.url=this.router.url));
    if(!BottomNavComponent.badgeSynced){
      BottomNavComponent.badgeSynced=true;
      this.api.messages().subscribe({
        next:res=>{ if(res.code===0){ const n=res.data.unreadCount ?? (res.data.list||[]).filter(m=>!m.read).length; this.unreadSvc.set(n); }
          else BottomNavComponent.badgeSynced=false; },
        // 角标失败不阻断页面，保留本地缓存；下次挂载再重试同步。
        error:()=>{ BottomNavComponent.badgeSynced=false; }
      });
    }
  }
  ngOnDestroy(){ this.subs.unsubscribe(); }
  isActive(path:string){
    const url=this.url.split('?')[0];
    if(path==='/') return url==='/';
    // /consult-messages 是咨询留言（归「我的」服务区），不能误亮「手术」页签。
    if(path==='/surgeries') return url.startsWith('/surgeries')||url.startsWith('/progress/')||url.startsWith('/consult/')||url.startsWith('/waiting/');
    return url.startsWith(path);
  }
}
