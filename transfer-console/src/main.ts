import { createApp } from 'vue';
// antd 4.x 的样式是 CSS-in-JS，运行时注入；这里只需要它的 reset
import 'ant-design-vue/dist/reset.css';
import './styles/main.css';
import App from './App.vue';

createApp(App).mount('#app');
