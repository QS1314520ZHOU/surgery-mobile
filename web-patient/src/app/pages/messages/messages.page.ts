import { Component, OnInit, inject } from '@angular/core';
import { DatePipe } from '@angular/common';
import { RouterLink, RouterLinkActive } from '@angular/router';
import { ApiService, MessageItem } from '../../core/api.service';

@Component({
  selector: 'app-messages',
  imports: [DatePipe, RouterLink, RouterLinkActive],
  templateUrl: './messages.page.html',
  styleUrl: './messages.page.scss',
})
export class MessagesPage implements OnInit {
  private api = inject(ApiService);
  list: MessageItem[] = [];

  ngOnInit(): void {
    this.api.messages().subscribe({
      next: (res) => {
        if (res.code === 0) this.list = res.data.list;
      },
    });
  }
}
