import type { Context } from '../../types/model'

export const lessonsPath='/agent/subtitle-lessons'
export type Line=Context & {focus:string}
export type Lesson={id:string;line:Line;title:string;question:string;answer:string}
export type SavedLesson={lesson:Lesson;createdAt:string;available:boolean}
