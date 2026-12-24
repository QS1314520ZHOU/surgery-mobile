import { Component, OnInit, inject } from '@angular/core';
import { RouterLink, RouterLinkActive } from '@angular/router';
import { ApiService, EducationItem } from '../../core/api.service';

@Component({
  selector: 'app-education',
  imports: [RouterLink, RouterLinkActive],
  templateUrl: './education.page.html',
  styleUrl: './education.page.scss',
})
export class EducationPage implements OnInit {
  private api = inject(ApiService);
  items: EducationItem[] = [];
  openId = '';

  ngOnInit(): void {
    this.api.education().subscribe({
      next: (res) => {
        if (res.code === 0) {
          this.items = res.data.items;
          if (this.items.length) this.openId = this.items[0].id;
        }
      },
    });
  }

  toggle(id: string): void {
    this.openId = this.openId === id ? '' : id;
  }
}
