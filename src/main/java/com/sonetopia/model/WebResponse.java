package com.sonetopia.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data 
@AllArgsConstructor 
@NoArgsConstructor 
@Builder 
public class WebResponse<T> {

  private T data;

  private String errors;

  /** Set together with {@code errors} when the error has a known code. */
  private ErrorCode code;
}
